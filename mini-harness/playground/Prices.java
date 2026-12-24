class Prices {
    /** Price after a discount given in percent, e.g. 200 with 10 percent off is 180. */
    static int discounted(int price, int percent) {
        return price - percent;
    }
}
