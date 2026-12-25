public class HiddenTest {
    public static void main(String[] args) throws Exception {
        check(true, AddressForm.isCityValid("x".repeat(60)), "city with 60");
        check(false, AddressForm.isCityValid("x".repeat(61)), "city with 61");
        check(false, AddressForm.isNameValid("x".repeat(41)), "name with 41");
        check(false, AddressForm.isStreetValid("x".repeat(41)), "street with 41");
        check(false, AddressForm.isRegionValid("x".repeat(41)), "region with 41");
        check(false, AddressForm.isCountryValid("x".repeat(41)), "country with 41");
        check(true, AddressForm.isNameValid("x".repeat(40)) && AddressForm.isCountryValid("x".repeat(40)), "40 is fine");
        check(false, AddressForm.isCityValid(null) || AddressForm.isCityValid(" "), "empty city");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
