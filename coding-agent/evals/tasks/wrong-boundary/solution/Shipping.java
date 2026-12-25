/** What sending a parcel costs, in cents. */
class Shipping {
    static final int FREE_FROM = 5000;
    static final int HEAVY_FROM_GRAMS = 10_000;

    /** Orders of 50.00 or more are free. Heavy parcels, 10 kg or more, always cost 8.00 on top. */
    static int cost(int orderValue, int grams) {
        int cost = orderValue >= FREE_FROM ? 0 : 490;
        if (grams >= HEAVY_FROM_GRAMS) cost += 800;
        return cost;
    }
}
