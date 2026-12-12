package bank;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Запись журнала транзакций (неизменяемый объект). Записываются и выполненные операции,
 * и отклонённые (например, из-за нехватки средств).
 */
public final class Transaction {

    /** Вид операции. */
    public enum Type {
        /** Открытие счёта с начальным балансом. */
        CREATE,
        /** Пополнение. */
        DEPOSIT,
        /** Снятие. */
        WITHDRAW,
        /** Перевод между счетами. */
        TRANSFER
    }

    /** Результат операции. */
    public enum Status {
        /** Операция выполнена. */
        SUCCESS,
        /** Операция отклонена, балансы не изменились. */
        REJECTED
    }

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private final long id;
    private final Instant time;
    private final String thread;
    private final Type type;
    private final Integer fromId;
    private final Integer toId;
    private final long amount;
    private final Status status;
    private final String message;
    private final Long fromBalanceAfter;
    private final Long toBalanceAfter;

    Transaction(long id, Type type, Integer fromId, Integer toId, long amount, Status status, String message,
                Long fromBalanceAfter, Long toBalanceAfter) {
        this.id = id;
        this.time = Instant.now();
        this.thread = Thread.currentThread().getName();
        this.type = type;
        this.fromId = fromId;
        this.toId = toId;
        this.amount = amount;
        this.status = status;
        this.message = message;
        this.fromBalanceAfter = fromBalanceAfter;
        this.toBalanceAfter = toBalanceAfter;
    }

    /** @return порядковый номер записи в журнале (сквозной, без пропусков) */
    public long getId() {
        return id;
    }

    /** @return время записи */
    public Instant getTime() {
        return time;
    }

    /** @return имя потока, выполнившего операцию */
    public String getThread() {
        return thread;
    }

    /** @return вид операции */
    public Type getType() {
        return type;
    }

    /** @return счёт-источник (null для CREATE и DEPOSIT) */
    public Integer getFromId() {
        return fromId;
    }

    /** @return счёт-получатель (null для WITHDRAW) */
    public Integer getToId() {
        return toId;
    }

    /** @return сумма в копейках */
    public long getAmount() {
        return amount;
    }

    /** @return результат операции */
    public Status getStatus() {
        return status;
    }

    /** @return пояснение (причина отказа) или пустая строка */
    public String getMessage() {
        return message;
    }

    /** @return баланс счёта-источника после операции (null, если счёта нет) */
    public Long getFromBalanceAfter() {
        return fromBalanceAfter;
    }

    /** @return баланс счёта-получателя после операции (null, если счёта нет) */
    public Long getToBalanceAfter() {
        return toBalanceAfter;
    }

    @Override
    public String toString() {
        String route;
        switch (type) {
            case CREATE:
                route = "-> #" + toId;
                break;
            case DEPOSIT:
                route = "-> #" + toId;
                break;
            case WITHDRAW:
                route = "#" + fromId + " ->";
                break;
            default:
                route = "#" + fromId + " -> #" + toId;
        }
        return String.format("#%06d | %s | %-12s | %-8s | %-14s | %12s | %-8s | %s",
                id, TIME.format(time), thread, type, route, Money.format(amount), status, message);
    }
}
