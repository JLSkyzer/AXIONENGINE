package dev.axion.diag;

import java.time.Instant;
import org.apache.logging.log4j.CloseableThreadContext;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;

/**
 * Relève dans le journal les erreurs d'AXION (ADR-191 D2) : les lignes {@code WARN} et {@code ERROR} de ses journaux
 * qui portent un code {@code E-xxxx} vont à un {@link ErrorHistory}. Le journal reste la seule écriture : rien n'est
 * dit deux fois.
 *
 * <p>Le mod en cause se désigne autour de l'appel qui journalise, par {@link #blaming(String)}.
 */
public final class LogCapture extends AbstractAppender {

    private static final String MOD_KEY = "axion.mod";

    private final ErrorHistory history;

    private LogCapture(ErrorHistory history) {
        super("axion-erreurs-" + Integer.toHexString(System.identityHashCode(history)), null, null, true,
                Property.EMPTY_ARRAY);
        this.history = history;
    }

    /**
     * Branche un relevé sur le journal du processus.
     *
     * @param history où vont les erreurs
     * @return le relevé branché
     */
    public static LogCapture attach(ErrorHistory history) {
        LogCapture capture = new LogCapture(history);
        capture.start();
        root().addAppender(capture);
        return capture;
    }

    /** Débranche le relevé. */
    public void detach() {
        root().removeAppender(this);
        stop();
    }

    private static Logger root() {
        return (Logger) LogManager.getRootLogger();
    }

    /**
     * Désigne le mod en cause des erreurs journalisées sur ce thread jusqu'à la fermeture.
     *
     * @param modId le mod ; vide, aucun n'est désigné
     * @return à fermer après l'appel de journal
     */
    public static CloseableThreadContext.Instance blaming(String modId) {
        return CloseableThreadContext.put(MOD_KEY, modId);
    }

    @Override
    public void append(LogEvent event) {
        if (!event.getLevel().isMoreSpecificThan(Level.WARN) || !ofAxion(event.getLoggerName())) {
            return;
        }
        history.record(Instant.ofEpochMilli(event.getTimeMillis()), event.getMessage().getFormattedMessage(),
                event.getContextData().getValue(MOD_KEY));
    }

    /** Les journaux d'AXION : ceux de ses classes, et ceux nommés {@code axion} ou {@code AXION…}. */
    private static boolean ofAxion(String logger) {
        return logger != null && (logger.startsWith("dev.axion.") || logger.equals("axion")
                || logger.startsWith("AXION"));
    }
}
