# Rules of this project

- Amounts are always cents, as long.
- Errors: throw AppException with a code, never another exception. If an amount is wrong, the code is AMOUNT_INVALID. If something is not possible in the current state, the code starts with STATE_, for example STATE_BALANCE_TOO_LOW for a missing balance.
- Methods that change something return nothing.
- If a method throws, nothing has changed.
