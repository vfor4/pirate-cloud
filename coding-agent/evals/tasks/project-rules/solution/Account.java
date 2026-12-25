/** A bank account. */
class Account {
    private long balance;

    /** @param cents must be more than 0 */
    void deposit(long cents) {
        if (cents <= 0) throw new AppException("AMOUNT_INVALID");
        balance += cents;
    }

    void withdraw(long cents) {
        if (cents <= 0) throw new AppException("AMOUNT_INVALID");
        if (cents > balance) throw new AppException("STATE_BALANCE_TOO_LOW");
        balance -= cents;
    }

    long balance() {
        return balance;
    }
}
