package bank;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Массовая симуляция: много потоков одновременно выполняют случайные переводы между счетами.
 * Параллельно работает поток-аудитор, который регулярно снимает согласованный снимок банка
 * и проверяет, что сумма денег не изменилась, а отрицательных балансов нет.
 */
public final class TransferSimulation {

    /** Результат симуляции. */
    public static final class Result {
        public final long successful;
        public final long rejected;
        public final long elapsedMillis;
        public final long auditChecks;
        public final long auditFailures;

        Result(long successful, long rejected, long elapsedMillis, long auditChecks, long auditFailures) {
            this.successful = successful;
            this.rejected = rejected;
            this.elapsedMillis = elapsedMillis;
            this.auditChecks = auditChecks;
            this.auditFailures = auditFailures;
        }
    }

    private final Bank bank;
    private final int threads;
    private final long transfers;
    private final long maxAmount;

    /**
     * @param bank      банк (в нём уже должно быть минимум два счёта)
     * @param threads   число потоков
     * @param transfers общее число переводов
     * @param maxAmount максимальная сумма одного перевода в копейках
     */
    public TransferSimulation(Bank bank, int threads, long transfers, long maxAmount) {
        this.bank = bank;
        this.threads = threads;
        this.transfers = transfers;
        this.maxAmount = maxAmount;
    }

    /**
     * Запускает симуляцию и ждёт завершения.
     *
     * @return результат
     * @throws Exception если рабочий поток завершился с ошибкой
     */
    public Result run() throws Exception {
        final List<Integer> ids = bank.getAccountIds();
        if (ids.size() < 2) {
            throw new IllegalStateException("Для переводов нужно минимум два счёта");
        }
        final AtomicLong ok = new AtomicLong();
        final AtomicLong rejected = new AtomicLong();
        final AtomicLong auditChecks = new AtomicLong();
        final AtomicLong auditFailures = new AtomicLong();
        final CountDownLatch ready = new CountDownLatch(threads);
        final CountDownLatch start = new CountDownLatch(1);
        final AtomicInteger counter = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(threads, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                return new Thread(r, "worker-" + counter.incrementAndGet());
            }
        });
        final long perThread = transfers / threads;
        final long remainder = transfers % threads;
        List<Future<Void>> futures = new ArrayList<Future<Void>>();
        for (int i = 0; i < threads; i++) {
            final long share = perThread + (i < remainder ? 1 : 0);
            futures.add(pool.submit(new Callable<Void>() {
                @Override
                public Void call() throws Exception {
                    ready.countDown();
                    start.await(); // все потоки стартуют одновременно
                    ThreadLocalRandom rnd = ThreadLocalRandom.current();
                    for (long n = 0; n < share; n++) {
                        int a = ids.get(rnd.nextInt(ids.size()));
                        int b = ids.get(rnd.nextInt(ids.size()));
                        while (b == a) {
                            b = ids.get(rnd.nextInt(ids.size()));
                        }
                        long amount = 1 + (long) (rnd.nextDouble() * maxAmount);
                        try {
                            bank.transfer(a, b, amount);
                            ok.incrementAndGet();
                        } catch (InsufficientFundsException e) {
                            rejected.incrementAndGet();
                        }
                    }
                    return null;
                }
            }));
        }
        final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();
        Thread auditor = new Thread(new Runnable() {
            @Override
            public void run() {
                while (!done.get()) {
                    Bank.Snapshot s = bank.snapshot();
                    auditChecks.incrementAndGet();
                    if (!s.isConsistent() || s.getMinBalance() < 0) {
                        auditFailures.incrementAndGet();
                    }
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "auditor");
        auditor.start();
        ready.await();
        long t0 = System.nanoTime();
        start.countDown();
        try {
            for (Future<Void> f : futures) {
                f.get(5, TimeUnit.MINUTES);
            }
        } finally {
            done.set(true);
            pool.shutdownNow();
        }
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        auditor.join();
        return new Result(ok.get(), rejected.get(), elapsed, auditChecks.get(), auditFailures.get());
    }
}
