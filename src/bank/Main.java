package bank;

import java.io.PrintStream;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * Демонстрация банковской системы.
 * Аргументы (все необязательны): [счетов=100] [переводов=20000] [потоков=8] [файл журнала=transactions.log]
 */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws Exception {
        PrintStream out = new PrintStream(System.out, true, "UTF-8");
        int accountsCount = args.length > 0 ? Integer.parseInt(args[0]) : 100;
        long transfers = args.length > 1 ? Long.parseLong(args[1]) : 20000;
        int threads = args.length > 2 ? Integer.parseInt(args[2]) : 8;
        String logFile = args.length > 3 ? args[3] : "transactions.log";

        TransactionLog log = new TransactionLog();
        Bank bank = new Bank(log);

        out.println("=== 1. Простые операции ===");
        int a = bank.createAccount("Анна", Money.of(500, 0));
        int b = bank.createAccount("Борис", Money.of(100, 0));
        out.println("Открыты счета " + a + " (Анна, 500.00) и " + b + " (Борис, 100.00)");
        bank.deposit(a, Money.of(50, 50));
        out.println("Пополнение счёта " + a + " на 50.50 -> баланс " + Money.format(bank.getBalance(a)));
        bank.withdraw(b, Money.of(30, 0));
        out.println("Снятие со счёта " + b + " 30.00 -> баланс " + Money.format(bank.getBalance(b)));
        try {
            bank.withdraw(b, Money.of(1000, 0));
        } catch (InsufficientFundsException e) {
            out.println("Отказ: " + e.getMessage());
        }
        bank.transfer(a, b, Money.of(200, 0));
        out.println("Перевод " + a + " -> " + b + " 200.00: " + Money.format(bank.getBalance(a)) + " / "
                + Money.format(bank.getBalance(b)));
        try {
            bank.transfer(b, a, Money.of(5000, 0));
        } catch (InsufficientFundsException e) {
            out.println("Отказ: " + e.getMessage());
        }

        out.println();
        out.println("=== 2. Массовые параллельные переводы ===");
        for (int i = 0; i < accountsCount; i++) {
            bank.createAccount("Клиент-" + (i + 1), Money.of(1000, 0));
        }
        Bank.Snapshot before = bank.snapshot();
        out.println("Счетов: " + bank.getAccountIds().size() + ", потоков: " + threads + ", переводов: " + transfers);
        out.println("Сумма денег до: " + Money.format(before.getTotal()));

        TransferSimulation.Result r = new TransferSimulation(bank, threads, transfers, Money.of(300, 0)).run();
        Bank.Snapshot after = bank.snapshot();

        out.println("Выполнено: " + r.successful + ", отклонено (не хватило денег): " + r.rejected
                + ", время: " + r.elapsedMillis + " мс");
        out.println("Сумма денег после: " + Money.format(after.getTotal()));
        out.println("Минимальный баланс: " + Money.format(after.getMinBalance()));
        out.println("Проверок аудитора во время работы: " + r.auditChecks + ", нарушений: " + r.auditFailures);

        out.println();
        out.println("=== 3. Проверка журнала ===");
        Map<Integer, Long> replayed = log.verifyJournal();
        boolean journalMatches = replayed.equals(after.getBalances());
        out.println("Записей в журнале: " + log.size() + " " + log.countByStatus());
        out.println("Балансы, восстановленные по журналу, совпадают с реальными: " + (journalMatches ? "да" : "НЕТ"));
        List<Transaction> all = log.entries();
        out.println("Последние записи журнала:");
        for (int i = Math.max(0, all.size() - 5); i < all.size(); i++) {
            out.println("  " + all.get(i));
        }
        log.writeTo(Paths.get(logFile));
        out.println("Журнал записан в файл: " + logFile);

        boolean ok = before.getTotal() == after.getTotal() && after.isConsistent() && after.getMinBalance() >= 0
                && r.auditFailures == 0 && journalMatches;
        out.println();
        out.println(ok ? "ИТОГ: все проверки пройдены" : "ИТОГ: ОШИБКА, проверки не пройдены");
        if (!ok) {
            System.exit(1);
        }
    }
}
