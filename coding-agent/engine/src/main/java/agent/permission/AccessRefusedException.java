package agent.permission;

import java.io.IOException;

/** The harness said no. The message goes to the model. */
public class AccessRefusedException extends IOException {
    public AccessRefusedException(String message) {
        super(message);
    }
}
