package ru.mirea.vinylstore.android;

import static ru.mirea.vinylstore.android.MainActivity.*;
import static ru.mirea.vinylstore.android.VinylStoreModels.*;
import static ru.mirea.vinylstore.android.VinylSession.execute;
import static ru.mirea.vinylstore.android.VinylValidation.*;

import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;

final class OrdersScreen {
    private static final String[] BULK_OPERATIONS = {"ARCHIVE", "RESTORE", "SET_STATUS", "ADD_TAG", "REMOVE_TAG"};
    private static final String[] IMPORT_MODES = {"CREATE_ONLY", "UPSERT_BY_EXTERNAL_ID"};
    private static final int MAX_CSV_BYTES = 5 * 1024 * 1024;

    private final MainActivity ui;
    private final VinylStoreApi api;
    private final ActivityResultLauncher<String[]> importPicker;
    private final ActivityResultLauncher<String> exportPicker;
    private final Set<String> selected = new LinkedHashSet<>();
    private String query = "";
    private int page;
    private String pendingDocument;
    private Uri pendingUri;
    private String importMode = IMPORT_MODES[0];
    private String exportQuery = "";

    OrdersScreen(MainActivity ui, Bundle state) {
        this.ui = ui;
        api = ui.api;
        if (state != null) {
            query = state.getString("orders.query", "");
            page = state.getInt("orders.page");
            pendingDocument = state.getString("orders.pending");
            String uri = state.getString("orders.pendingUri");
            if (uri != null) pendingUri = Uri.parse(uri);
            importMode = state.getString("orders.importMode", IMPORT_MODES[0]);
            exportQuery = state.getString("orders.exportQuery", "");
        }
        importPicker = ui.registerForActivityResult(new ActivityResultContracts.OpenDocument(),
                uri -> receiveDocument("import", uri));
        exportPicker = ui.registerForActivityResult(new ActivityResultContracts.CreateDocument("text/csv"),
                uri -> receiveDocument("export", uri));
    }

    boolean hasPendingDocument() { return pendingDocument != null; }

    private void receiveDocument(String operation, Uri uri) {
        pendingDocument = uri == null ? null : operation;
        pendingUri = uri;
        resumeDocument();
    }

    void resumeDocument() {
        CurrentUser user = ui.user();
        if (pendingUri == null || user == null || user.passwordChangeRequired() || !user.canEditOrders()
                || ui.isBusy()) return;
        Uri uri = pendingUri;
        String operation = pendingDocument;
        pendingUri = null;
        pendingDocument = null;
        if ("import".equals(operation)) previewCsv(uri, importMode);
        else saveCsv(uri, exportQuery);
    }

    void save(Bundle state) {
        state.putString("orders.query", query);
        state.putInt("orders.page", page);
        state.putString("orders.pending", pendingDocument);
        if (pendingUri != null) state.putString("orders.pendingUri", pendingUri.toString());
        state.putString("orders.importMode", importMode);
        state.putString("orders.exportQuery", exportQuery);
    }

    void show() {
        selected.clear();
        if (hasPendingDocument()) {
            ui.button(ui.screen("Заказы", ui::menu), "Загрузить заказы", () -> load(query, page));
            resumeDocument();
        } else {
            load(query, page);
        }
    }

    private void load(String filter, int requestedPage) {
        ui.work(() -> {
            Page<Order> result = execute(api.orders(filter, requestedPage));
            if (requestedPage > 0 && result.content().isEmpty()) {
                return execute(api.orders(filter, Math.max(0, result.totalPages() - 1)));
            }
            return result;
        }, result -> {
            query = filter;
            page = result.page();
            render(result);
        });
    }

    private void render(Page<Order> result) {
        LinearLayout body = ui.stack();
        EditText search = ui.field(body, "Поиск и фильтр заказов", query);
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return false;
            search(value(search));
            return true;
        });
        LinearLayout searchActions = ui.row(body);
        ui.button(searchActions, "Найти", () -> search(value(search)));
        ui.button(searchActions, "Фильтры", () -> filterHelp(search));
        Button bulk = null;
        if (ui.user().canEditOrders()) {
            LinearLayout actions = ui.row(body);
            ui.button(actions, "Новый заказ", () -> openForm(null));
            ui.button(actions, "CSV", this::csvMenu);
            bulk = ui.button(body, bulkTitle(), this::bulkMenu);
            bulk.setEnabled(!selected.isEmpty());
        }
        Button selectionAction = bulk;
        SwipeRefreshLayout refresh = new SwipeRefreshLayout(ui);
        if (result.content().isEmpty()) {
            ScrollView empty = new ScrollView(ui);
            LinearLayout emptyBody = ui.stack();
            ui.text(emptyBody, "Заказы не найдены", 17);
            empty.addView(emptyBody);
            refresh.addView(empty);
        } else {
            refresh.addView(ui.list(result.content(), (row, order) -> {
                ui.button(row, order.albumTitle() + " · " + order.externalId(), () -> open(order.id()));
                ui.text(row, order.customerName() + " · " + label(order.status()) + " · "
                        + order.totalPrice() + " ₽" + (order.archived() ? " · Архив" : ""), 15);
                if (selectionAction != null) {
                    CheckBox checked = ui.check(row, "Выбрать заказ " + order.externalId(), selected.contains(order.id()));
                    checked.setOnCheckedChangeListener((view, active) -> {
                        if (active && selected.size() >= 500) {
                            checked.setChecked(false);
                            ui.message("Можно выбрать не более 500 заказов.");
                            return;
                        }
                        if (active) selected.add(order.id());
                        else selected.remove(order.id());
                        selectionAction.setText(bulkTitle());
                        selectionAction.setEnabled(!selected.isEmpty());
                    });
                }
            }));
        }
        refresh.setOnRefreshListener(() -> {
            refresh.setRefreshing(false);
            load(query, page);
        });
        body.addView(refresh, new LinearLayout.LayoutParams(-1, 0, 1));
        ui.text(body, "Страница " + (page + 1) + " из " + Math.max(1, result.totalPages())
                + " · Заказов: " + result.totalElements(), 14);
        LinearLayout pagination = ui.row(body);
        ui.button(pagination, "Предыдущая", () -> load(query, page - 1)).setEnabled(page > 0);
        ui.button(pagination, "Следующая", () -> load(query, page + 1)).setEnabled(!result.last());
        ui.display("Заказы", ui::menu, body);
    }

    private void search(String filter) {
        if (!query.equals(filter)) selected.clear();
        load(filter, 0);
    }

    private void filterHelp(EditText search) {
        String[] commands = {"archived:true", "archived:all", "status:new", "paid:yes",
                "priority:high", "price>=1000", "record:", "tag:"};
        String[] labels = {"Только архив", "Включая архив", "Новые заказы", "Оплаченные",
                "Высокий приоритет", "От 1000 ₽", "Код пластинки", "Тег"};
        new AlertDialog.Builder(ui).setTitle("Добавить условие поиска")
                .setItems(labels, (dialog, index) -> {
                    String prefix = value(search);
                    search.setText((prefix.isEmpty() ? "" : prefix + " ") + commands[index]);
                    search.setSelection(search.length());
                    search.requestFocus();
                }).show();
    }

    private void open(String id) {
        ui.request(api.order(id), this::detail);
    }

    private void detail(Order order) {
        LinearLayout body = ui.screen("Заказ " + order.externalId(), () -> load(query, page));
        LinearLayout card = ui.card(body);
        ui.text(card, order.albumTitle() + " · " + order.artist(), 21);
        ui.text(card, "Покупатель: " + order.customerName() + "\nПочта: " + shown(order.email())
                + "\nТелефон: " + shown(order.phone()) + "\nДата: " + shown(order.orderedOn())
                + "\nКод пластинки: " + shown(order.recordCode()) + "\nКоличество: " + order.quantity()
                + "\nСумма: " + order.totalPrice() + " ₽\nОплата: " + (order.paid() ? "да" : "нет")
                + "\nСтатус: " + label(order.status()) + "\nПриоритет: " + label(order.priorityLevel())
                + "\nТеги: " + String.join(", ", order.tags()) + (order.archived() ? "\nВ архиве" : ""), 16);
        if (!ui.user().canEditOrders()) return;
        if (order.archived()) {
            ui.button(body, "Восстановить", () -> ui.request(api.restoreOrder(order.id()), this::detail));
            if (ui.user().isAdmin()) ui.button(body, "Удалить окончательно", () ->
                    ui.confirm("Удалить заказ?", "Заказ и его заметки будут удалены.", "Удалить",
                            () -> ui.request(api.deleteOrder(order.id()), ignored -> {
                                selected.remove(order.id());
                                load(query, page);
                            })));
        } else {
            ui.button(body, "Редактировать", () -> openForm(order));
            ui.button(body, "Архивировать", () -> ui.request(api.archiveOrder(order.id()), this::detail));
        }
        ui.button(body, "Заметки", () -> notes(order));
    }

    private void openForm(Order order) {
        ui.request(api.records(false), all -> {
            List<Vinyl> choices = new ArrayList<>();
            for (Vinyl vinyl : all) {
                if (vinyl.active() || order != null && vinyl.id().equals(order.recordId())) choices.add(vinyl);
            }
            if (choices.isEmpty()) {
                ui.message("Для заказа нужна активная пластинка из справочника.");
                return;
            }
            orderForm(order, choices);
        });
    }

    private void orderForm(Order order, List<Vinyl> records) {
        boolean creating = order == null;
        LinearLayout body = ui.screen(creating ? "Новый заказ" : "Редактировать заказ",
                creating ? () -> load(query, page) : () -> open(order.id()));
        EditText externalId = ui.field(body, "Номер заказа", creating ? "" : order.externalId());
        int initialRecord = 0;
        List<String> options = new ArrayList<>();
        options.add("Выберите пластинку");
        for (Vinyl vinyl : records) {
            options.add(vinyl.code() + " · " + vinyl.name());
            if (!creating && vinyl.id().equals(order.recordId())) initialRecord = options.size() - 1;
        }
        Spinner record = ui.choice(body, "Пластинка", options, initialRecord);
        EditText album = ui.field(body, "Название альбома", creating ? "" : order.albumTitle());
        EditText artist = ui.field(body, "Исполнитель", creating ? "" : order.artist());
        if (creating) {
            record.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, android.view.View item, int position, long id) {
                    if (position == 0) return;
                    Vinyl vinyl = records.get(position - 1);
                    album.setText(vinyl.name());
                    artist.setText(vinyl.artist());
                }
                @Override public void onNothingSelected(AdapterView<?> parent) {}
            });
        }
        EditText buyer = ui.field(body, "Покупатель", creating ? "" : order.customerName());
        EditText email = ui.field(body, "Почта покупателя", creating ? "" : order.email(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText phone = ui.field(body, "Телефон покупателя (+7…)", creating ? "" : order.phone(), InputType.TYPE_CLASS_PHONE);
        EditText date = ui.field(body, "Дата заказа (ГГГГ-ММ-ДД)", creating ? LocalDate.now() : order.orderedOn());
        EditText amount = ui.field(body, "Итоговая сумма, ₽", creating ? "" : order.totalPrice(),
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText quantity = ui.field(body, "Количество", creating ? 1 : order.quantity(), InputType.TYPE_CLASS_NUMBER);
        Spinner status = statusPicker(body, creating ? "NEW" : order.status());
        CheckBox paid = ui.check(body, "Оплачено", !creating && order.paid());
        EditText tagInput = ui.field(body, "Теги через запятую", creating ? "" : String.join(", ", order.tags()));
        ui.button(body, "Сохранить заказ", () -> ui.validate(() -> {
            if (record.getSelectedItemPosition() == 0) throw new IllegalArgumentException("Выберите пластинку.");
            String number = optional(phone);
            if (number != null && !number.matches("\\+7\\d{10}")) {
                throw new IllegalArgumentException("Введите телефон в формате +7 и десять цифр.");
            }
            OrderRequest request = new OrderRequest(required(value(externalId), "Номер заказа", 100),
                    required(value(album), "Название альбома", 200), required(value(artist), "Исполнитель", 120),
                    required(value(buyer), "Покупатель", 100), optional(email), number, date(value(date)),
                    records.get(record.getSelectedItemPosition() - 1).id(),
                    STATUSES[status.getSelectedItemPosition()], money(value(amount), "9999999999.99"), paid.isChecked(),
                    tags(value(tagInput)), integer(value(quantity), "Количество", 1, 1000), creating ? null : order.version());
            ui.request(creating ? api.createOrder(request) : api.updateOrder(order.id(), request), this::detail);
        }));
    }

    private Spinner statusPicker(LinearLayout body, String status) {
        return ui.choice(body, "Статус", Arrays.stream(STATUSES).map(VinylValidation::label).collect(java.util.stream.Collectors.toList()),
                Arrays.asList(STATUSES).indexOf(status));
    }

    private void notes(Order order) {
        ui.request(api.notes(order.id()), notes -> {
            LinearLayout body = ui.screen("Заметки · " + order.externalId(), () -> open(order.id()));
            ui.button(body, "Добавить заметку", () -> noteForm(order, null));
            if (notes.isEmpty()) ui.text(body, "Заметок пока нет", 16);
            for (Note note : notes) {
                LinearLayout card = ui.card(body);
                ui.text(card, (note.pinned() ? "Закреплена · " : "") + shown(note.authorName())
                        + "\n" + shown(note.createdAt()), 14);
                ui.text(card, note.body(), 16);
                if (ui.user().isAdmin() || ui.user().id().equals(note.authorId())) {
                    LinearLayout actions = ui.row(card);
                    ui.button(actions, "Изменить", () -> noteForm(order, note));
                    ui.button(actions, "Удалить", () -> ui.confirm("Удалить заметку?", note.body(), "Удалить",
                            () -> ui.request(api.deleteNote(order.id(), note.id()), ignored -> notes(order))));
                }
            }
        });
    }

    private void noteForm(Order order, Note note) {
        LinearLayout body = ui.screen(note == null ? "Новая заметка" : "Редактировать заметку", () -> notes(order));
        EditText text = ui.field(body, "Текст заметки", note == null ? "" : note.body(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        CheckBox pinned = ui.check(body, "Закрепить", note != null && note.pinned());
        ui.button(body, "Сохранить заметку", () -> ui.validate(() -> {
            NoteRequest request = new NoteRequest(required(value(text), "Текст заметки", 4000), pinned.isChecked(),
                    note == null ? null : note.version());
            ui.request(note == null ? api.createNote(order.id(), request)
                    : api.updateNote(order.id(), note.id(), request), ignored -> notes(order));
        }));
    }

    private String bulkTitle() { return "Массовые операции · " + selected.size(); }

    private void bulkMenu() {
        if (selected.isEmpty()) return;
        LinearLayout body = ui.screen("Выбрано заказов: " + selected.size(), () -> load(query, page));
        String[] labels = {"Архивировать", "Восстановить", "Изменить статус", "Добавить тег", "Удалить тег"};
        for (int i = 0; i < BULK_OPERATIONS.length; i++) {
            String action = BULK_OPERATIONS[i];
            String label = labels[i];
            ui.button(body, label, () -> bulkForm(action, label));
        }
        ui.button(body, "Снять выделение", () -> { selected.clear(); load(query, page); });
    }

    private void bulkForm(String action, String label) {
        LinearLayout body = ui.screen(label, this::bulkMenu);
        Spinner status = action.equals("SET_STATUS") ? statusPicker(body, "NEW") : null;
        EditText tag = action.endsWith("_TAG") ? ui.field(body, "Тег", "") : null;
        ui.button(body, "Применить к " + selected.size() + " заказам", () -> ui.validate(() -> {
            BulkRequest request = new BulkRequest(Set.copyOf(selected), action,
                    status == null ? null : STATUSES[status.getSelectedItemPosition()],
                    tag == null ? null : required(value(tag), "Тег", 50));
            ui.request(api.bulk(request), result -> {
                selected.clear();
                LinearLayout summary = ui.screen("Результат операции", () -> load(query, page));
                ui.text(summary, "Успешно: " + result.succeeded() + " из " + result.requested()
                        + "\nОшибок: " + result.failures().size(), 18);
                for (BulkFailure failure : result.failures()) {
                    ui.text(summary, failure.id() + "\n" + failure.message(), 14);
                }
                ui.button(summary, "Вернуться к заказам", () -> load(query, page));
            });
        }));
    }

    private void csvMenu() {
        new AlertDialog.Builder(ui).setTitle("CSV заказов")
                .setItems(new String[]{"Импортировать новые заказы", "Импортировать с обновлением по номеру", "Экспортировать по текущему фильтру"},
                        (dialog, item) -> {
                            if (item == 2) {
                                pendingDocument = "export";
                                exportQuery = query;
                                exportPicker.launch("orders-" + LocalDate.now() + ".csv");
                            } else {
                                pendingDocument = "import";
                                importMode = IMPORT_MODES[item];
                                importPicker.launch(new String[]{"text/*", "application/csv", "application/vnd.ms-excel", "application/octet-stream"});
                            }
                        }).show();
    }

    private void previewCsv(Uri uri, String mode) {
        ui.work(() -> {
            MultipartBody.Part file = csvPart(uri);
            return new PendingImport(file, execute(api.previewCsv(file, mode)));
        }, pending -> {
            CsvPreview result = pending.preview();
            LinearLayout body = ui.screen("Проверка CSV", () -> load(query, page));
            ui.text(body, "Строк: " + result.totalRows() + "\nКорректных: " + result.validRows()
                    + "\nС ошибками: " + result.invalidRows(), 18);
            for (CsvIssue issue : result.issues()) ui.text(body, issueText(issue), 14);
            if (result.invalidRows() == 0 && result.validRows() > 0) {
                ui.button(body, "Подтвердить импорт", () -> ui.request(api.importCsv(pending.file(), mode), imported -> {
                    LinearLayout summary = ui.screen("Результат импорта", () -> load(query, 0));
                    ui.text(summary, "Создано: " + imported.created() + "\nОбновлено: " + imported.updated()
                            + "\nПропущено: " + imported.skipped(), 18);
                    for (CsvIssue issue : imported.issues()) ui.text(summary, issueText(issue), 14);
                    ui.button(summary, "Вернуться к заказам", () -> load(query, 0));
                }));
            }
        });
    }

    private static String issueText(CsvIssue issue) {
        return "Строка " + issue.row() + " · " + issue.field() + " · " + issue.message();
    }

    private MultipartBody.Part csvPart(Uri uri) throws IOException {
        try (InputStream input = ui.getContentResolver().openInputStream(uri)) {
            if (input == null) throw new IOException("Не удалось открыть CSV.");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_CSV_BYTES) throw new IOException("Не удалось импортировать CSV: размер превышает 5 МБ.");
                bytes.write(buffer, 0, count);
            }
            return MultipartBody.Part.createFormData("file", "orders.csv",
                    RequestBody.create(bytes.toByteArray(), MediaType.get("text/csv")));
        }
    }

    private void saveCsv(Uri uri, String filter) {
        ui.work(() -> {
            try (ResponseBody response = execute(api.exportCsv(filter));
                 InputStream input = response.byteStream();
                 OutputStream output = ui.getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("Не удалось открыть файл для записи.");
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            return null;
        }, ignored -> {
            load(query, page);
            ui.message("CSV сохранён.");
        });
    }

    private record PendingImport(MultipartBody.Part file, CsvPreview preview) {}
}
