---
name: add-discount
description: Add or change a discount in Price.java. Use it for every request about discounts.
---
1. Write the test first, in PriceTest.java, with one price just below the limit, one exactly on it and one above it.
2. Prices are whole cents. Never use double or float.
3. A discount is rounded down, so the customer never pays less than agreed.
4. Run `bash test.sh` at the end.
