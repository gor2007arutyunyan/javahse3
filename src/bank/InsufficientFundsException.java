package bank;

/**
 * Недостаточно средств на счёте: операция отклонена, баланс не изменился.
 */
public class InsufficientFundsException extends Exception {
    private static final long serialVersionUID = 1L;

    private final int accountId;
    private final long requested;
    private final long available;

    /**
     * @param accountId номер счёта, с которого не хватило денег
     * @param requested запрошенная сумма в копейках
     * @param available доступная сумма в копейках
     */
    public InsufficientFundsException(int accountId, long requested, long available) {
        super("Недостаточно средств на счёте " + accountId + ": запрошено " + Money.format(requested)
                + ", доступно " + Money.format(available));
        this.accountId = accountId;
        this.requested = requested;
        this.available = available;
    }

    /** @return номер счёта */
    public int getAccountId() {
        return accountId;
    }

    /** @return запрошенная сумма в копейках */
    public long getRequested() {
        return requested;
    }

    /** @return доступная сумма в копейках */
    public long getAvailable() {
        return available;
    }
}
