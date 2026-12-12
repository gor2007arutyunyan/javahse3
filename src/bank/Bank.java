package bank;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Модель банка, с которой одновременно работают много потоков.
 * <p>
 * <b>Как обеспечена корректность:</b>
 * <ul>
 * <li>каждый счёт имеет свою блокировку ({@link Account}); баланс меняется только под ней;</li>
 * <li>перевод захватывает блокировки обоих счетов <b>в порядке возрастания номеров</b>. Все потоки
 * берут блокировки в одном порядке, поэтому циклического ожидания и взаимной блокировки не бывает
 * (в том числе когда одновременно идут переводы A-&gt;B и B-&gt;A);</li>
 * <li>проверка достаточности средств и списание выполняются под одной блокировкой, поэтому
 * отрицательный баланс невозможен;</li>
 * <li>списание с одного счёта и зачисление на другой происходят, пока удерживаются обе блокировки,
 * поэтому деньги не теряются и не создаются: общая сумма при переводах сохраняется;</li>
 * <li>запись в журнал делается под теми же блокировками, поэтому журнал точно отражает порядок операций.</li>
 * </ul>
 */
public final class Bank {
    private final ConcurrentMap<Integer, Account> accounts = new ConcurrentHashMap<Integer, Account>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    /** Сколько денег должно быть в банке: начальные балансы плюс пополнения минус снятия. */
    private final AtomicLong moneySupply = new AtomicLong();
    /** Защищает согласованность "список счетов - moneySupply" при создании счетов и снимках. */
    private final ReadWriteLock structure = new ReentrantReadWriteLock();
    private final TransactionLog log;

    /**
     * @param log журнал, в который банк записывает все операции
     */
    public Bank(TransactionLog log) {
        this.log = log;
    }

    /** @return журнал транзакций банка */
    public TransactionLog getLog() {
        return log;
    }

    /**
     * Открывает счёт с начальным балансом.
     *
     * @param owner          владелец
     * @param initialBalance начальный баланс в копейках (не меньше нуля)
     * @return номер нового счёта
     * @throws IllegalArgumentException если баланс отрицательный
     */
    public int createAccount(String owner, long initialBalance) {
        if (initialBalance < 0) {
            throw new IllegalArgumentException("Начальный баланс не может быть отрицательным");
        }
        structure.writeLock().lock();
        try {
            int id = nextId.getAndIncrement();
            accounts.put(id, new Account(id, owner, initialBalance));
            moneySupply.addAndGet(initialBalance);
            log.record(Transaction.Type.CREATE, null, id, initialBalance, Transaction.Status.SUCCESS,
                    "владелец: " + owner, null, initialBalance);
            return id;
        } finally {
            structure.writeLock().unlock();
        }
    }

    /**
     * Пополнение счёта.
     *
     * @param accountId номер счёта
     * @param amount    сумма в копейках (больше нуля)
     * @return запись журнала
     * @throws IllegalArgumentException если сумма не положительна или счёта нет
     */
    public Transaction deposit(int accountId, long amount) {
        requirePositive(amount);
        Account account = require(accountId);
        account.lock();
        try {
            account.credit(amount);
            moneySupply.addAndGet(amount);
            return log.record(Transaction.Type.DEPOSIT, null, accountId, amount, Transaction.Status.SUCCESS, "",
                    null, account.balanceLocked());
        } finally {
            account.unlock();
        }
    }

    /**
     * Снятие со счёта. Если денег не хватает, операция отклоняется (и записывается в журнал как REJECTED).
     *
     * @param accountId номер счёта
     * @param amount    сумма в копейках (больше нуля)
     * @return запись журнала
     * @throws InsufficientFundsException если на счёте недостаточно средств
     * @throws IllegalArgumentException   если сумма не положительна или счёта нет
     */
    public Transaction withdraw(int accountId, long amount) throws InsufficientFundsException {
        requirePositive(amount);
        Account account = require(accountId);
        account.lock();
        try {
            long balance = account.balanceLocked();
            if (balance < amount) {
                log.record(Transaction.Type.WITHDRAW, accountId, null, amount, Transaction.Status.REJECTED,
                        "недостаточно средств", balance, null);
                throw new InsufficientFundsException(accountId, amount, balance);
            }
            account.debit(amount);
            moneySupply.addAndGet(-amount);
            return log.record(Transaction.Type.WITHDRAW, accountId, null, amount, Transaction.Status.SUCCESS, "",
                    account.balanceLocked(), null);
        } finally {
            account.unlock();
        }
    }

    /**
     * Перевод между счетами. Атомарен: либо деньги списаны и зачислены, либо ничего не изменилось.
     *
     * @param fromId номер счёта-источника
     * @param toId   номер счёта-получателя
     * @param amount сумма в копейках (больше нуля)
     * @return запись журнала
     * @throws InsufficientFundsException если на счёте-источнике недостаточно средств
     * @throws IllegalArgumentException   если сумма не положительна, счета совпадают или счёта нет
     */
    public Transaction transfer(int fromId, int toId, long amount) throws InsufficientFundsException {
        requirePositive(amount);
        if (fromId == toId) {
            throw new IllegalArgumentException("Нельзя переводить деньги на тот же счёт (" + fromId + ")");
        }
        Account from = require(fromId);
        Account to = require(toId);
        // единый порядок захвата блокировок исключает взаимную блокировку потоков
        Account first = fromId < toId ? from : to;
        Account second = fromId < toId ? to : from;
        first.lock();
        try {
            second.lock();
            try {
                long fromBalance = from.balanceLocked();
                if (fromBalance < amount) {
                    log.record(Transaction.Type.TRANSFER, fromId, toId, amount, Transaction.Status.REJECTED,
                            "недостаточно средств", fromBalance, to.balanceLocked());
                    throw new InsufficientFundsException(fromId, amount, fromBalance);
                }
                to.credit(amount); // при переполнении бросит исключение до списания: деньги не пропадут
                from.debit(amount);
                return log.record(Transaction.Type.TRANSFER, fromId, toId, amount, Transaction.Status.SUCCESS, "",
                        from.balanceLocked(), to.balanceLocked());
            } finally {
                second.unlock();
            }
        } finally {
            first.unlock();
        }
    }

    /**
     * @param accountId номер счёта
     * @return баланс счёта в копейках
     * @throws IllegalArgumentException если счёта нет
     */
    public long getBalance(int accountId) {
        return require(accountId).getBalance();
    }

    /** @return номера всех счетов по возрастанию */
    public List<Integer> getAccountIds() {
        List<Integer> ids = new ArrayList<Integer>(accounts.keySet());
        Collections.sort(ids);
        return ids;
    }

    /**
     * Согласованный снимок банка: все счета блокируются (в порядке номеров) и читаются одновременно,
     * поэтому ни один перевод не может быть "посередине". Сумма в снимке должна быть равна
     * {@link Snapshot#getExpectedTotal()}.
     *
     * @return снимок состояния всех счетов
     */
    public Snapshot snapshot() {
        structure.readLock().lock();
        try {
            List<Integer> ids = getAccountIds();
            List<Account> locked = new ArrayList<Account>(ids.size());
            try {
                for (Integer id : ids) {
                    Account a = accounts.get(id);
                    a.lock();
                    locked.add(a);
                }
                Map<Integer, Long> balances = new TreeMap<Integer, Long>();
                long total = 0;
                for (Account a : locked) {
                    balances.put(a.getId(), a.balanceLocked());
                    total += a.balanceLocked();
                }
                return new Snapshot(balances, total, moneySupply.get());
            } finally {
                for (int i = locked.size() - 1; i >= 0; i--) {
                    locked.get(i).unlock();
                }
            }
        } finally {
            structure.readLock().unlock();
        }
    }

    private Account require(int accountId) {
        Account a = accounts.get(accountId);
        if (a == null) {
            throw new IllegalArgumentException("Счёт " + accountId + " не найден");
        }
        return a;
    }

    private static void requirePositive(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Сумма операции должна быть больше нуля");
        }
    }

    /** Согласованный снимок балансов всех счетов. */
    public static final class Snapshot {
        private final Map<Integer, Long> balances;
        private final long total;
        private final long expectedTotal;

        Snapshot(Map<Integer, Long> balances, long total, long expectedTotal) {
            this.balances = balances;
            this.total = total;
            this.expectedTotal = expectedTotal;
        }

        /** @return балансы счетов (номер - копейки) */
        public Map<Integer, Long> getBalances() {
            return Collections.unmodifiableMap(balances);
        }

        /** @return сумма балансов всех счетов в копейках */
        public long getTotal() {
            return total;
        }

        /** @return сколько денег должно быть в банке: начальные балансы + пополнения - снятия */
        public long getExpectedTotal() {
            return expectedTotal;
        }

        /** @return true, если сумма балансов равна ожидаемой */
        public boolean isConsistent() {
            return total == expectedTotal;
        }

        /** @return наименьший баланс среди счетов (0, если счетов нет) */
        public long getMinBalance() {
            long min = Long.MAX_VALUE;
            for (long b : balances.values()) {
                min = Math.min(min, b);
            }
            return balances.isEmpty() ? 0 : min;
        }
    }
}
