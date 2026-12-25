/** Checks what people type into the address form. */
class AddressForm {
    static boolean isNameValid(String value) {
        if (value == null) return false;
        if (value.isBlank()) return false;
        if (value.length() > 40) return false;
        return true;
    }

    static boolean isStreetValid(String value) {
        if (value == null) return false;
        if (value.isBlank()) return false;
        if (value.length() > 40) return false;
        return true;
    }

    static boolean isCityValid(String value) {
        if (value == null) return false;
        if (value.isBlank()) return false;
        if (value.length() > 40) return false;
        return true;
    }

    static boolean isRegionValid(String value) {
        if (value == null) return false;
        if (value.isBlank()) return false;
        if (value.length() > 40) return false;
        return true;
    }

    static boolean isCountryValid(String value) {
        if (value == null) return false;
        if (value.isBlank()) return false;
        if (value.length() > 40) return false;
        return true;
    }
}
