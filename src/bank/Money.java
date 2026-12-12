package bank;

/**
 * Вспомогательные функции для денежных сумм. Все суммы в программе хранятся
 * в копейках в типе {@code long}, чтобы не было ошибок округления, как у {@code double}.
 */
public final class Money {
    private Money() {
    }

    /**
     * @param rubles  целые рубли
     * @param kopecks копейки (0..99)
     * @return сумма в копейках
     */
    public static long of(long rubles, int kopecks) {
        return rubles * 100 + kopecks;
    }

    /**
     * @param cents сумма в копейках
     * @return строка вида {@code 1234.50}
     */
    public static String format(long cents) {
        long abs = Math.abs(cents);
        return (cents < 0 ? "-" : "") + (abs / 100) + "." + (abs % 100 < 10 ? "0" : "") + (abs % 100);
    }
}
