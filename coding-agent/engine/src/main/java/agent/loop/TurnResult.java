package agent.loop;

/**
 * @param text the model's last text, or an explanation if the turn did not complete
 * @param steps how many model calls the turn needed
 */
public record TurnResult(TurnEnd end, String text, int steps, double costUsd) {}
