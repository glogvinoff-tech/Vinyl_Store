package ru.mirea.vinylstore.android;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

final class VinylValidation {
    static final String[] STATUSES = {"NEW", "PAID", "SHIPPED", "COMPLETED", "CANCELED"};
    static final String[] ROLES = {"VIEWER", "MANAGER", "ADMIN"};

    private VinylValidation() {}

    static void password(String password, String email) {
        String localPart = email.split("@", 2)[0].toLowerCase(Locale.ROOT);
        if (password.length() < 12 || password.getBytes(StandardCharsets.UTF_8).length > 72
                || !password.chars().anyMatch(Character::isUpperCase)
                || !password.chars().anyMatch(Character::isLowerCase)
                || !password.chars().anyMatch(Character::isDigit)
                || password.chars().allMatch(Character::isLetterOrDigit)) {
            throw new IllegalArgumentException("Пароль должен содержать минимум 12 символов, "
                    + "не более 72 байт, заглавную и строчную букву, цифру и спецсимвол.");
        }
        if (localPart.length() >= 4 && password.toLowerCase(Locale.ROOT).contains(localPart)) {
            throw new IllegalArgumentException("Пароль не должен содержать часть адреса до @.");
        }
    }

    static String required(String value, String label, int limit) {
        if (value.isEmpty() || value.length() > limit) {
            throw new IllegalArgumentException(label + " — от 1 до " + limit + " символов.");
        }
        return value;
    }

    static BigDecimal money(String value, String maximum) {
        try {
            BigDecimal amount = new BigDecimal(value.replace(',', '.'));
            if (amount.scale() <= 2 && amount.compareTo(new BigDecimal("0.01")) >= 0
                    && amount.compareTo(new BigDecimal(maximum)) <= 0) return amount;
        } catch (NumberFormatException ignored) {
            // Use the same message for malformed and out-of-range amounts.
        }
        throw new IllegalArgumentException("Введите сумму от 0,01 до " + maximum + " с точностью до копеек.");
    }

    static int integer(String value, String label, int min, int max) {
        try {
            int number = Integer.parseInt(value);
            if (number >= min && number <= max) return number;
        } catch (NumberFormatException ignored) {
            // Use the same message for malformed and out-of-range values.
        }
        throw new IllegalArgumentException(label + " — целое число от " + min + " до " + max + ".");
    }

    static String date(String value) {
        if (value.isEmpty()) return null;
        try {
            LocalDate date = LocalDate.parse(value);
            if (!date.isAfter(LocalDate.now())) return date.toString();
        } catch (DateTimeParseException ignored) {
            // Report the expected date format.
        }
        throw new IllegalArgumentException("Введите дату в формате ГГГГ-ММ-ДД, не позднее сегодняшней.");
    }

    static Set<String> tags(String value) {
        Set<String> tags = new LinkedHashSet<>();
        for (String part : value.split(",")) {
            String tag = part.trim();
            if (!tag.isEmpty()) tags.add(required(tag, "Тег", 50));
        }
        if (tags.size() > 20) throw new IllegalArgumentException("Допустимо не более 20 тегов.");
        return tags;
    }

    static String label(String value) {
        if (value == null) return "—";
        return switch (value) {
            case "NEW" -> "Новый";
            case "PAID" -> "Оплачен";
            case "SHIPPED" -> "Отправлен";
            case "COMPLETED" -> "Завершён";
            case "CANCELED" -> "Отменён";
            case "LOW" -> "Низкий";
            case "MEDIUM" -> "Средний";
            case "HIGH" -> "Высокий";
            case "CRITICAL" -> "Критический";
            case "NOT_APPLICABLE" -> "Не применяется";
            case "VIEWER" -> "Наблюдатель";
            case "MANAGER" -> "Менеджер";
            case "ADMIN" -> "Администратор";
            default -> value;
        };
    }
}
