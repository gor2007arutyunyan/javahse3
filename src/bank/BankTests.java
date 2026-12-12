package bank;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Самопроверка без внешних библиотек: {@code java -cp out bank.BankTests}. */
public final class BankTests {
    private static int checks;
    private static int failures;
    private static java.io.PrintStream out;

    private BankTests() {
    }

    private static void check(String name, boolean cond) {
        checks++;
        if (!cond) {
            failures++;
            out.println("ПРОВАЛ: " + name);
        }
    }

    public static void main(String[] args) throws Exception {
        out = new java.io.PrintStream(System.out, true, "UTF-8");
        basics();
        invalidArguments();
        concurrentTransfers();
        oppositeTransfersNoDeadlock();
        mixedOperations();
        snapshotWhileCreating();
        out.println("Проверок: " + checks + ", провалов: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void basics() throws Exception {
        TransactionLog log = new TransactionLog();
        Bank bank = new Bank(log);
        int a = bank.createAccount("A", 10000);
        int b = bank.createAccount("B", 0);
        bank.deposit(b, 500);
        check("пополнение", bank.getBalance(b) == 500);
        bank.withdraw(a, 2500);
        check("снятие", bank.getBalance(a) == 7500);
        bank.transfer(a, b, 1500);
        check("перевод списал", bank.getBalance(a) == 6000);
        check("перевод зачислил", bank.getBalance(b) == 2000);
        try {
            bank.withdraw(b, 2001);
            check("снятие больше баланса отклонено", false);
        } catch (InsufficientFundsException e) {
            check("снятие больше баланса отклонено", e.getAvailable() == 2000 && bank.getBalance(b) == 2000);
        }
        try {
            bank.transfer(b, a, 5000);
            check("перевод больше баланса отклонён", false);
        } catch (InsufficientFundsException e) {
            check("перевод больше баланса отклонён", bank.getBalance(b) == 2000 && bank.getBalance(a) == 6000);
        }
        check("снятие всей суммы допустимо", bank.withdraw(b, 2000).getStatus() == Transaction.Status.SUCCESS);
        check("баланс ноль", bank.getBalance(b) == 0);
        check("журнал: 2 создания + 4 успешных + 2 отказа", log.size() == 8);
        check("журнал: отказов 2", log.countByStatus().get(Transaction.Status.REJECTED) == 2);
        check("журнал проходит проверку", log.verifyJournal().get(a) == 6000L);
        check("история счёта A", log.historyOf(a).size() == 4);
        check("снимок согласован", bank.snapshot().isConsistent());
        check("Money.format", Money.format(123450).equals("1234.50") && Money.format(5).equals("0.05"));
    }

    private static void invalidArguments() throws Exception {
        Bank bank = new Bank(new TransactionLog());
        int a = bank.createAccount("A", 100);
        int b = bank.createAccount("B", 100);
        check("сумма 0", throwsIae(bank, "dep0", a, b));
        check("отрицательная сумма", throwsIae(bank, "wdNeg", a, b));
        check("перевод на тот же счёт", throwsIae(bank, "same", a, b));
        check("несуществующий счёт", throwsIae(bank, "unknown", a, b));
        check("отрицательный начальный баланс", throwsIae(bank, "negCreate", a, b));
        check("некорректные вызовы не попали в журнал", bank.getLog().size() == 2);
        check("балансы не изменились", bank.getBalance(a) == 100 && bank.getBalance(b) == 100);
    }

    private static boolean throwsIae(Bank bank, String kind, int a, int b) {
        try {
            if (kind.equals("dep0")) {
                bank.deposit(a, 0);
            } else if (kind.equals("wdNeg")) {
                bank.withdraw(a, -5);
            } else if (kind.equals("same")) {
                bank.transfer(a, a, 10);
            } else if (kind.equals("unknown")) {
                bank.transfer(a, 999, 10);
            } else {
                bank.createAccount("X", -1);
            }
        } catch (IllegalArgumentException e) {
            return true;
        } catch (InsufficientFundsException e) {
            return false;
        }
        return false;
    }

    private static void concurrentTransfers() throws Exception {
        TransactionLog log = new TransactionLog();
        Bank bank = new Bank(log);
        int accounts = 50;
        for (int i = 0; i < accounts; i++) {
            bank.createAccount("C" + i, 100000);
        }
        long total = bank.snapshot().getTotal();
        TransferSimulation.Result r = new TransferSimulation(bank, 16, 100000, 60000).run();
        Bank.Snapshot s = bank.snapshot();
        check("сумма сохранилась", s.getTotal() == total);
        check("нет отрицательных балансов", s.getMinBalance() >= 0);
        check("аудитор не нашёл нарушений", r.auditFailures == 0);
        check("аудитор работал", r.auditChecks > 0);
        check("все переводы учтены", r.successful + r.rejected == 100000);
        check("были и успешные, и отклонённые", r.successful > 0 && r.rejected > 0);
        check("размер журнала", log.size() == accounts + r.successful + r.rejected);
        Map<Integer, Long> replay = log.verifyJournal();
        check("журнал воспроизводит балансы", replay.equals(s.getBalances()));
    }

    private static void oppositeTransfersNoDeadlock() throws Exception {
        final Bank bank = new Bank(new TransactionLog());
        final int a = bank.createAccount("A", 1000000);
        final int b = bank.createAccount("B", 1000000);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Void>> fs = new ArrayList<Future<Void>>();
        for (int t = 0; t < 8; t++) {
            final boolean forward = t % 2 == 0;
            fs.add(pool.submit(new Callable<Void>() {
                @Override
                public Void call() throws Exception {
                    for (int i = 0; i < 50000; i++) {
                        try {
                            if (forward) {
                                bank.transfer(a, b, 1);
                            } else {
                                bank.transfer(b, a, 1);
                            }
                        } catch (InsufficientFundsException e) {
                            // допустимо
                        }
                    }
                    return null;
                }
            }));
        }
        boolean finished = true;
        try {
            for (Future<Void> f : fs) {
                f.get(60, TimeUnit.SECONDS);
            }
        } catch (java.util.concurrent.TimeoutException e) {
            finished = false;
        }
        pool.shutdownNow();
        check("встречные переводы не вызвали deadlock", finished);
        check("сумма двух счетов сохранилась", bank.getBalance(a) + bank.getBalance(b) == 2000000);
    }

    private static void mixedOperations() throws Exception {
        final Bank bank = new Bank(new TransactionLog());
        final int n = 20;
        for (int i = 0; i < n; i++) {
            bank.createAccount("M" + i, 10000);
        }
        final AtomicLong net = new AtomicLong(); // пополнения минус снятия
        final CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(12);
        List<Future<Void>> fs = new ArrayList<Future<Void>>();
        for (int t = 0; t < 12; t++) {
            fs.add(pool.submit(new Callable<Void>() {
                @Override
                public Void call() throws Exception {
                    start.await();
                    ThreadLocalRandom r = ThreadLocalRandom.current();
                    for (int i = 0; i < 20000; i++) {
                        int x = 1 + r.nextInt(n);
                        int y = 1 + r.nextInt(n);
                        long amt = 1 + r.nextInt(5000);
                        try {
                            switch (r.nextInt(3)) {
                                case 0:
                                    bank.deposit(x, amt);
                                    net.addAndGet(amt);
                                    break;
                                case 1:
                                    bank.withdraw(x, amt);
                                    net.addAndGet(-amt);
                                    break;
                                default:
                                    if (x != y) {
                                        bank.transfer(x, y, amt);
                                    }
                            }
                        } catch (InsufficientFundsException e) {
                            // допустимо
                        }
                    }
                    return null;
                }
            }));
        }
        start.countDown();
        for (Future<Void> f : fs) {
            f.get(60, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        Bank.Snapshot s = bank.snapshot();
        check("итог = начальная сумма + пополнения - снятия", s.getTotal() == n * 10000L + net.get());
        check("снимок согласован с учётом пополнений/снятий", s.isConsistent());
        check("нет отрицательных балансов (смешанные операции)", s.getMinBalance() >= 0);
        check("журнал воспроизводит балансы (смешанные операции)",
                bank.getLog().verifyJournal().equals(s.getBalances()));
    }

    private static void snapshotWhileCreating() throws Exception {
        final Bank bank = new Bank(new TransactionLog());
        bank.createAccount("seed", 1000);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Void> creator = pool.submit(new Callable<Void>() {
            @Override
            public Void call() {
                for (int i = 0; i < 2000; i++) {
                    bank.createAccount("N" + i, 100);
                }
                return null;
            }
        });
        Future<Long> auditor = pool.submit(new Callable<Long>() {
            @Override
            public Long call() {
                long bad = 0;
                for (int i = 0; i < 500; i++) {
                    if (!bank.snapshot().isConsistent()) {
                        bad++;
                    }
                }
                return bad;
            }
        });
        creator.get(60, TimeUnit.SECONDS);
        check("снимки согласованы при открытии счетов", auditor.get(60, TimeUnit.SECONDS) == 0L);
        pool.shutdownNow();
        List<Transaction> entries = bank.getLog().entries();
        boolean contiguous = true;
        for (int i = 0; i < entries.size(); i++) {
            contiguous &= entries.get(i).getId() == i + 1;
        }
        check("номера журнала идут без пропусков", contiguous);
    }
}
