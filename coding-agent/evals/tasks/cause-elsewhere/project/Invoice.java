class Invoice {
    static final int VAT = 19;

    /** The tax on top of a net amount. */
    static long vat(long net) {
        return Money.percent(net, VAT);
    }
}
