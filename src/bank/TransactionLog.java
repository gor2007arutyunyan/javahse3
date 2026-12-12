package bank;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Потокобезопасный журнал транзакций. Запись добавляется банком, пока удерживаются блокировки
 * затронутых счетов, поэтому порядок номеров записей по каждому счёту совпадает с порядком
 * реальных операций над этим счётом. Это позволяет проверить журнал "проигрыванием"
 * ({@link #verifyJournal()}): по записям восстанавливаются все балансы.
 */
public final class TransactionLog {
    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentLinkedQueue<Transaction> entries = new ConcurrentLinkedQueue<Transaction>();

    /** Добавляет запись; вызывается банком под блокировкой счетов. */
    Transaction record(Transaction.Type type, Integer fromId, Integer toId, long amount, Transaction.Status status,
                       String message, Long fromBalanceAfter, Long toBalanceAfter) {
        Transaction t = new Transaction(sequence.incrementAndGet(), type, fromId, toId, amount, status, message,
                fromBalanceAfter, toBalanceAfter);
        entries.add(t);
        return t;
    }

    /** @return число записей в журнале */
    public int size() {
        return entries.size();
    }

    /** @return копия журнала, отсортированная по номеру записи */
    public List<Transaction> entries() {
        List<Transaction> copy = new ArrayList<Transaction>(entries);
        Collections.sort(copy, new Comparator<Transaction>() {
            @Override
            public int compare(Transaction a, Transaction b) {
                return Long.compare(a.getId(), b.getId());
            }
        });
        return copy;
    }

    /**
     * @param accountId номер счёта
     * @return записи, в которых участвует счёт, по порядку
     */
    public List<Transaction> historyOf(int accountId) {
        List<Transaction> result = new ArrayList<Transaction>();
        for (Transaction t : entries()) {
            if ((t.getFromId() != null && t.getFromId() == accountId) || (t.getToId() != null && t.getToId() == accountId)) {
                result.add(t);
            }
        }
        return result;
    }

    /** @return количество записей по каждому результату операции */
    public Map<Transaction.Status, Long> countByStatus() {
        Map<Transaction.Status, Long> counts = new EnumMap<Transaction.Status, Long>(Transaction.Status.class);
        for (Transaction.Status s : Transaction.Status.values()) {
            counts.put(s, 0L);
        }
        for (Transaction t : entries) {
            counts.put(t.getStatus(), counts.get(t.getStatus()) + 1);
        }
        return counts;
    }

    /**
     * Записывает журнал в текстовый файл (UTF-8), по одной записи на строку.
     *
     * @param file путь к файлу
     * @throws IOException при ошибке записи
     */
    public void writeTo(Path file) throws IOException {
        BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8);
        try {
            w.write("номер | время | поток | операция | маршрут | сумма | результат | примечание");
            w.newLine();
            for (Transaction t : entries()) {
                w.write(t.toString());
                w.newLine();
            }
        } finally {
            w.close();
        }
    }

    /**
     * Проверка журнала: последовательно применяет выполненные операции и убеждается, что
     * номера идут без пропусков, баланс ни разу не стал отрицательным, а указанные в записях
     * балансы после операции совпадают с пересчитанными.
     *
     * @return восстановленные по журналу балансы счетов (номер счёта - копейки)
     * @throws IllegalStateException если журнал противоречив
     */
    public Map<Integer, Long> verifyJournal() {
        Map<Integer, Long> balances = new TreeMap<Integer, Long>();
        long expectedId = 1;
        for (Transaction t : entries()) {
            if (t.getId() != expectedId++) {
                throw new IllegalStateException("В журнале пропущена запись перед #" + t.getId());
            }
            if (t.getStatus() == Transaction.Status.SUCCESS) {
                apply(balances, t);
            }
            check(balances, t.getFromId(), t.getFromBalanceAfter(), t);
            check(balances, t.getToId(), t.getToBalanceAfter(), t);
        }
        return balances;
    }

    private static void apply(Map<Integer, Long> balances, Transaction t) {
        switch (t.getType()) {
            case CREATE:
                balances.put(t.getToId(), t.getAmount());
                break;
            case DEPOSIT:
                change(balances, t.getToId(), t.getAmount(), t);
                break;
            case WITHDRAW:
                change(balances, t.getFromId(), -t.getAmount(), t);
                break;
            default:
                change(balances, t.getFromId(), -t.getAmount(), t);
                change(balances, t.getToId(), t.getAmount(), t);
        }
    }

    private static void change(Map<Integer, Long> balances, int id, long delta, Transaction t) {
        Long old = balances.get(id);
        if (old == null) {
            throw new IllegalStateException("Запись #" + t.getId() + " относится к несуществующему счёту " + id);
        }
        long now = old + delta;
        if (now < 0) {
            throw new IllegalStateException("Запись #" + t.getId() + " приводит к отрицательному балансу счёта " + id);
        }
        balances.put(id, now);
    }

    private static void check(Map<Integer, Long> balances, Integer id, Long recorded, Transaction t) {
        if (id == null || recorded == null) {
            return;
        }
        Long computed = balances.get(id);
        if (computed == null || !computed.equals(recorded)) {
            throw new IllegalStateException("Запись #" + t.getId() + ": баланс счёта " + id + " в журнале "
                    + Money.format(recorded) + ", по пересчёту " + (computed == null ? "нет счёта" : Money.format(computed)));
        }
    }
}
