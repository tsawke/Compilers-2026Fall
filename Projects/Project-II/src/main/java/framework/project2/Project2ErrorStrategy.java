package framework.project2;

import org.antlr.v4.runtime.DefaultErrorStrategy;
import org.antlr.v4.runtime.Parser;

/** Reports local recovery diagnostics while retaining ANTLR's recovery behavior. */
public final class Project2ErrorStrategy extends DefaultErrorStrategy {

    private final ErrorReporter reporter;

    public Project2ErrorStrategy(ErrorReporter reporter) {
        this.reporter = reporter;
    }

    @Override
    protected void reportMissingToken(Parser recognizer) {
        if (inErrorRecoveryMode(recognizer)) {
            return;
        }

        beginErrorCondition(recognizer);

        int tokenType = getExpectedTokens(recognizer).getMinElement();
        int line = recognizer.getCurrentToken().getLine() - 1;
        reporter.reportMissing(tokenType, line);
    }

    @Override
    protected void reportUnwantedToken(Parser recognizer) {
        if (inErrorRecoveryMode(recognizer)) {
            return;
        }

        beginErrorCondition(recognizer);

        int tokenType = recognizer.getCurrentToken().getType();
        int line = recognizer.getCurrentToken().getLine() - 1;
        reporter.reportExtraneous(tokenType, line);
    }
}
