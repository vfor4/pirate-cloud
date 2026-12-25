import java.util.List;

class Order {
    private final List<Long> prices;
    private final int customerYears;

    Order(List<Long> prices, int customerYears) {
        this.prices = prices;
        this.customerYears = customerYears;
    }

    long total() {
        long sum = prices.stream().mapToLong(Long::longValue).sum();
        return sum - Discount.forCustomer(customerYears, sum);
    }
}
