package bank;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Банковский счёт. Баланс защищён собственной блокировкой счёта: любое чтение или изменение
 * баланса выполняется, пока поток удерживает эту блокировку. Блокировкой управляет {@link Bank}:
 * для перевода он захватывает блокировки двух счетов в порядке возрастания номеров, поэтому
 * взаимная блокировка потоков (deadlock) невозможна.
 */
public final class Account {
    private final int id;
    private final String owner;
    private final ReentrantLock lock = new ReentrantLock();
    private long balance; // в копейках, изменяется только под lock

    Account(int id, String owner, long initialBalance) {
        this.id = id;
        this.owner = owner;
        this.balance = initialBalance;
    }

    /** @return номер счёта */
    public int getId() {
        return id;
    }

    /** @return владелец счёта */
    public String getOwner() {
        return owner;
    }

    /**
     * Потокобезопасное чтение баланса.
     *
     * @return баланс в копейках
     */
    public long getBalance() {
        lock.lock();
        try {
            return balance;
        } finally {
            lock.unlock();
        }
    }

    void lock() {
        lock.lock();
    }

    void unlock() {
        lock.unlock();
    }

    /** Баланс без захвата блокировки: вызывать только когда блокировка уже удерживается. */
    long balanceLocked() {
        return balance;
    }

    /** Зачисление; вызывать только под блокировкой счёта. */
    void credit(long amount) {
        try {
            balance = Math.addExact(balance, amount);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Переполнение баланса счёта " + id);
        }
    }

    /** Списание; вызывать только под блокировкой счёта после проверки достаточности средств. */
    void debit(long amount) {
        balance -= amount;
    }
}
