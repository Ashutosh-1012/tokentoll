package com.gateway.llm_gateway.incident;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Redacts PII, credentials, bearer tokens, and common prompt-injection directives
 * before text is embedded or stored inside incident_docs or sent to an analyzer LLM.
 */
@Component
public class SensitiveDataRedactor {

    private static final Pattern EMAIL_PATTERN =
            Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern CARD_PATTERN =
            Pattern.compile("\\b(?:\\d[ -]*?){13,19}\\b");
    private static final Pattern PHONE_PATTERN =
            Pattern.compile("(?<!\\d)(?:\\+\\d{1,3}[ -]?)?(?:\\(\\d{3}\\)|\\d{3})[ -]\\d{3}[ -]\\d{4}(?!\\d)");
    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern API_KEY_PATTERN =
            Pattern.compile("\\b(?:sk-|lgk_live_|lgk_admin_|ghp_|AKIA)[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern INJECTION_PATTERN =
            Pattern.compile("(?i)(?:ignore\\s+(?:all\\s+)?previous\\s+instructions|system\\s+prompt|override\\s+instructions)");

    public String redact(String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = input;
        out = BEARER_PATTERN.matcher(out).replaceAll("Bearer [REDACTED_TOKEN]");
        out = API_KEY_PATTERN.matcher(out).replaceAll("[REDACTED_KEY]");
        out = EMAIL_PATTERN.matcher(out).replaceAll("[REDACTED_EMAIL]");
        out = CARD_PATTERN.matcher(out).replaceAll("[REDACTED_CARD]");
        out = PHONE_PATTERN.matcher(out).replaceAll("[REDACTED_PHONE]");
        out = INJECTION_PATTERN.matcher(out).replaceAll("[REDACTED_DIRECTIVE]");
        return out;
    }

    public boolean containsSensitiveData(String input) {
        if (input == null || input.isEmpty()) {
            return false;
        }
        return !redact(input).equals(input);
    }
}
