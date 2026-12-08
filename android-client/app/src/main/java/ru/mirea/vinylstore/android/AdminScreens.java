package ru.mirea.vinylstore.android;

import static ru.mirea.vinylstore.android.MainActivity.*;
import static ru.mirea.vinylstore.android.VinylStoreModels.*;
import static ru.mirea.vinylstore.android.VinylValidation.*;

import android.text.InputType;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class AdminScreens {
    private final MainActivity ui;
    private final VinylStoreApi api;

    AdminScreens(MainActivity ui) {
        this.ui = ui;
        api = ui.api;
    }

    void analytics() {
        ui.request(api.analytics(), data -> {
            LinearLayout body = ui.screen("Аналитика", ui::menu);
            LinearLayout overview = ui.card(body);
            ui.text(overview, "Всего заказов: " + data.total() + "\nАктивных: " + data.active()
                    + "\nАрхивных: " + data.archived() + "\nОплачено: " + data.paidCount()
                    + "\nСредняя сумма: " + shown(data.averageTotalPrice()) + " ₽", 18);
            group(body, "По пластинкам", data.byRecord());
            group(body, "По статусам", data.byStatus());
            group(body, "По приоритету", data.byPriority());
        });
    }

    private void group(LinearLayout body, String title, List<NamedCount> counts) {
        LinearLayout card = ui.card(body);
        ui.text(card, title, 19);
        if (counts.isEmpty()) ui.text(card, "Нет данных", 15);
        for (NamedCount count : counts) ui.text(card, label(count.name()) + " · " + count.count(), 15);
    }

    void records() {
        ui.request(api.records(false), records -> {
            LinearLayout body = ui.stack();
            if (ui.user().isAdmin()) ui.button(body, "Новая пластинка", () -> recordForm(null));
            if (records.isEmpty()) ui.text(body, "Справочник пуст", 16);
            body.addView(ui.list(records, (row, record) -> {
                ui.text(row, record.name() + " · " + record.code(), 18);
                ui.text(row, shown(record.artist()) + " · " + (record.active() ? "Активна" : "Отключена")
                        + "\nЦена: " + shown(record.price()) + " ₽ · Остаток: " + record.stock(), 15);
                if (ui.user().isAdmin()) {
                    LinearLayout actions = ui.row(row);
                    ui.button(actions, "Изменить", () -> recordForm(record));
                    ui.button(actions, record.active() ? "Отключить" : "Включить",
                            () -> ui.request(api.setRecordActive(record.id(), !record.active(), record.version()),
                                    ignored -> records()));
                }
            }), new LinearLayout.LayoutParams(-1, 0, 1));
            ui.display("Справочник пластинок", ui::menu, body);
        });
    }

    private void recordForm(Vinyl record) {
        boolean creating = record == null;
        LinearLayout body = ui.screen(creating ? "Новая пластинка" : "Редактировать пластинку", this::records);
        EditText code = ui.field(body, "Код", creating ? "" : record.code());
        EditText title = ui.field(body, "Название", creating ? "" : record.name());
        EditText artist = ui.field(body, "Исполнитель", creating ? "" : record.artist());
        EditText year = ui.field(body, "Год выпуска", creating ? "" : record.releaseYear(), InputType.TYPE_CLASS_NUMBER);
        EditText genre = ui.field(body, "Жанр", creating ? "" : record.genre());
        EditText price = ui.field(body, "Цена, ₽", creating ? "" : record.price(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText stock = ui.field(body, "Остаток", creating ? 0 : record.stock(), InputType.TYPE_CLASS_NUMBER);
        EditText discount = ui.field(body, "Скидка, %", creating ? 0 : record.discountPercent(), InputType.TYPE_CLASS_NUMBER);
        EditText tagInput = ui.field(body, "Теги через запятую", creating ? "" : String.join(", ", record.tags()));
        EditText description = ui.field(body, "Описание", creating ? "" : record.description(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        CheckBox active = ui.check(body, "Активна", creating || record.active());
        ui.button(body, "Сохранить пластинку", () -> ui.validate(() -> {
            VinylRequest request = new VinylRequest(required(value(code), "Код", 50),
                    required(value(title), "Название", 200),
                    value(year).isEmpty() ? null : integer(value(year), "Год", 1900, 2100),
                    required(value(artist), "Исполнитель", 120), optional(genre),
                    money(value(price), "99999999.99"), integer(value(stock), "Остаток", 0, Integer.MAX_VALUE),
                    creating ? null : record.cover(), optional(description), active.isChecked(),
                    creating ? null : record.version(), new ArrayList<>(tags(value(tagInput))),
                    creating ? List.of() : record.images(), integer(value(discount), "Скидка", 0, 90));
            ui.request(creating ? api.createRecord(request) : api.updateRecord(record.id(), request), ignored -> records());
        }));
    }

    void users(int page) {
        ui.request(api.users(page), data -> {
            LinearLayout body = ui.stack();
            ui.button(body, "Создать пользователя", () -> userForm(null, page));
            if (data.content().isEmpty()) ui.text(body, "Пользователи не найдены", 16);
            body.addView(ui.list(data.content(), (row, user) -> {
                ui.text(row, user.displayName() + "\n" + user.email(), 18);
                ui.text(row, names(user.roles()) + " · " + (user.enabled() ? "Включён" : "Отключён")
                        + (user.passwordChangeRequired() ? "\nТребуется смена пароля" : ""), 15);
                ui.button(row, "Изменить", () -> userForm(user, page));
                ui.button(row, "Сбросить пароль", () -> reset(user, page));
            }), new LinearLayout.LayoutParams(-1, 0, 1));
            pagination(body, data, this::users);
            ui.display("Пользователи", ui::menu, body);
        });
    }

    private void userForm(User user, int page) {
        boolean creating = user == null;
        LinearLayout body = ui.screen(creating ? "Создать пользователя" : "Редактировать пользователя", () -> users(page));
        EditText email = ui.field(body, "Электронная почта", creating ? "" : user.email(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText name = ui.field(body, "Имя", creating ? "" : user.displayName());
        EditText temporary = creating ? ui.secret(body, "Временный пароль") : null;
        CheckBox enabled = creating ? null : ui.check(body, "Учётная запись включена", user.enabled());
        List<CheckBox> boxes = new ArrayList<>();
        ui.text(body, "Роли", 16);
        for (String role : ROLES) {
            boxes.add(ui.check(body, label(role), creating ? role.equals("VIEWER") : user.roles().contains(role)));
        }
        ui.button(body, "Сохранить пользователя", () -> ui.validate(() -> {
            Set<String> roles = new LinkedHashSet<>();
            for (int i = 0; i < ROLES.length; i++) {
                if (boxes.get(i).isChecked()) roles.add(ROLES[i]);
            }
            if (roles.isEmpty()) throw new IllegalArgumentException("Выберите хотя бы одну роль.");
            String address = required(value(email), "Почта", 254);
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(address).matches()) {
                throw new IllegalArgumentException("Введите корректный адрес электронной почты.");
            }
            String displayName = required(value(name), "Имя", 160);
            if (creating) {
                String candidate = temporary.getText().toString();
                password(candidate, address);
                ui.request(api.createUser(new CreateUser(address, displayName, candidate, roles)), ignored -> users(page));
            } else {
                UpdateUser request = new UpdateUser(address, displayName, enabled.isChecked(), roles, user.version());
                boolean editingSelf = user.email().equalsIgnoreCase(ui.user().email());
                ui.request(api.updateUser(user.id(), request), ignored -> {
                    if (!editingSelf) {
                        users(page);
                    } else {
                        ui.work(ui.session::refreshUser, current -> {
                            if (current != null && current.isAdmin() && !current.passwordChangeRequired()) users(page);
                            else ui.route();
                        });
                    }
                });
            }
        }));
    }

    private void reset(User user, int page) {
        LinearLayout body = ui.screen("Сброс пароля", () -> users(page));
        ui.text(body, user.email(), 17);
        EditText temporary = ui.secret(body, "Новый временный пароль");
        ui.button(body, "Установить временный пароль", () -> ui.validate(() -> {
            String candidate = temporary.getText().toString();
            password(candidate, user.email());
            ui.request(api.resetPassword(user.id(), new TemporaryPassword(candidate)), ignored -> {
                if (user.email().equalsIgnoreCase(ui.user().email())) {
                    ui.work(() -> { ui.session.logout(); return null; }, result -> ui.route());
                } else {
                    users(page);
                }
            });
        }));
    }

    void audit(String query, int page) {
        ui.request(api.audit(query, page), data -> {
            LinearLayout body = ui.stack();
            EditText search = ui.field(body, "Поиск по журналу", query);
            ui.button(body, "Найти события", () -> audit(value(search), 0));
            if (data.content().isEmpty()) ui.text(body, "События не найдены", 16);
            body.addView(ui.list(data.content(), (row, event) -> {
                ui.text(row, event.summary(), 17);
                ui.text(row, event.eventType() + " · " + event.entityType()
                        + "\n" + shown(event.actorEmail()) + " · " + shown(event.occurredAt())
                        + "\nID запроса: " + shown(event.correlationId()), 14);
            }), new LinearLayout.LayoutParams(-1, 0, 1));
            pagination(body, data, index -> audit(query, index));
            ui.display("Журнал аудита", ui::menu, body);
        });
    }

    private void pagination(LinearLayout body, Page<?> data, java.util.function.IntConsumer load) {
        ui.text(body, "Страница " + (data.page() + 1) + " из " + Math.max(1, data.totalPages()), 14);
        LinearLayout buttons = ui.row(body);
        ui.button(buttons, "Предыдущая", () -> load.accept(data.page() - 1)).setEnabled(data.page() > 0);
        ui.button(buttons, "Следующая", () -> load.accept(data.page() + 1)).setEnabled(!data.last());
    }
}
