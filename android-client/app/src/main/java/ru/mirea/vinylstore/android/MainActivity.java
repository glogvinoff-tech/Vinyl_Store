package ru.mirea.vinylstore.android;

import static ru.mirea.vinylstore.android.VinylStoreModels.*;
import static ru.mirea.vinylstore.android.VinylSession.execute;
import static ru.mirea.vinylstore.android.VinylValidation.*;

import android.os.Bundle;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public final class MainActivity extends AppCompatActivity {
    private static final int INK = Color.rgb(52, 44, 34);
    private static final int PAPER = Color.rgb(255, 252, 246);
    VinylSession session;
    VinylStoreApi api;
    private VinylStoreApplication app;
    private FrameLayout content;
    private TextView heading;
    private ProgressBar progress;
    private Runnable back;
    private boolean busy;
    private boolean showingLogin;
    private int screenGeneration;
    private OrdersScreen orders;
    private AdminScreens admin;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        app = (VinylStoreApplication) getApplication();
        session = app.session;
        api = session.api;
        content = findViewById(R.id.content);
        heading = findViewById(R.id.heading);
        progress = findViewById(R.id.progress);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screen), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(dp(18) + safe.left, safe.top, dp(18) + safe.right, safe.bottom);
            return insets;
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (busy) return;
                if (back == null) finish();
                else back.run();
            }
        });
        orders = new OrdersScreen(this, state);
        admin = new AdminScreens(this);
        screen("Vinyl Store", null);
        work(() -> { session.restore(); return null; }, ignored -> route());
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        orders.save(state);
    }

    CurrentUser user() { return session.user(); }

    boolean isBusy() { return busy; }

    void route() {
        if (user() == null) login();
        else if (user().passwordChangeRequired()) passwordScreen(true);
        else if (orders.hasPendingDocument() && user().canEditOrders()) orders.show();
        else menu();
    }

    private void login() {
        LinearLayout form = screen("Vinyl Store", null);
        showingLogin = true;
        TextView signIn = text(form, "Вход в систему", 20);
        signIn.setTypeface(null, Typeface.BOLD);
        EditText email = field(form, "Электронная почта", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        EditText password = secret(form, "Пароль");
        button(form, "Войти", () -> {
            String address = value(email);
            String candidate = password.getText().toString();
            if (address.isEmpty() || candidate.isEmpty()) {
                message("Введите электронную почту и пароль.");
                return;
            }
            password.setText("");
            work(() -> { session.login(address, candidate); return null; }, ignored -> route());
        });
    }

    void menu() {
        CurrentUser user = user();
        if (user == null || user.passwordChangeRequired()) {
            route();
            return;
        }
        LinearLayout body = screen("Vinyl Store", null);
        text(body, user.displayName() + "\n" + user.email() + "\n" + names(user.roles()), 17);
        button(body, "Заказы", orders::show);
        button(body, "Аналитика", admin::analytics);
        button(body, "Справочник пластинок", admin::records);
        if (user.isAdmin()) {
            button(body, "Пользователи", () -> admin.users(0));
            button(body, "Журнал аудита", () -> admin.audit("", 0));
        }
        button(body, "Сменить пароль", () -> passwordScreen(false));
        button(body, "Выйти", this::logout);
    }

    private void passwordScreen(boolean initial) {
        LinearLayout body = screen(initial ? "Замена временного пароля" : "Смена пароля",
                initial ? null : this::menu);
        text(body, "Минимум 12 символов, включая заглавную и строчную букву, цифру и спецсимвол.", 15);
        EditText old = initial ? null : secret(body, "Текущий пароль");
        EditText next = secret(body, "Новый пароль");
        EditText repeat = secret(body, "Повторите новый пароль");
        button(body, "Сохранить пароль", () -> validate(() -> {
            String previous = old == null ? null : old.getText().toString();
            String candidate = next.getText().toString();
            if (!candidate.equals(repeat.getText().toString())) throw new IllegalArgumentException("Пароли не совпадают.");
            if (!initial && previous.isEmpty()) throw new IllegalArgumentException("Введите текущий пароль.");
            password(candidate, user().email());
            work(() -> { session.changePassword(initial, previous, candidate); return null; }, ignored -> {
                route();
                if (!initial) message("Пароль изменён. Войдите с новым паролем.");
            });
        }));
        if (initial) button(body, "Выйти", this::logout);
    }

    private void logout() {
        work(() -> { session.logout(); return null; }, ignored -> login());
    }

    <T> void request(retrofit2.Call<T> call, Consumer<T> success) {
        work(() -> execute(call), success);
    }

    <T> void work(Callable<T> action, Consumer<T> success) {
        if (busy) return;
        busy = true;
        int generation = screenGeneration;
        progress.setVisibility(View.VISIBLE);
        app.worker.execute(() -> {
            try {
                T result = action.call();
                runOnUiThread(() -> complete(generation, () -> success.accept(result)));
            } catch (Exception failure) {
                runOnUiThread(() -> complete(generation, () -> {
                    if (user() == null && !showingLogin) login();
                    String error = failure.getMessage();
                    message(failure instanceof VinylSession.ApiException || failure instanceof java.io.IOException
                            && error != null && (error.startsWith("Сохран") || error.startsWith("Не удалось"))
                            ? error : "Не удалось выполнить запрос. Проверьте подключение к серверу.");
                }));
            }
        });
    }

    private void complete(int generation, Runnable result) {
        if (isFinishing() || isDestroyed()) return;
        busy = false;
        progress.setVisibility(View.GONE);
        if (generation == screenGeneration) result.run();
    }

    LinearLayout screen(String title, Runnable backAction) {
        LinearLayout body = stack();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(body);
        display(title, backAction, scroll);
        return body;
    }

    void display(String title, Runnable backAction, View screen) {
        screenGeneration++;
        showingLogin = false;
        WindowCompat.getInsetsController(getWindow(), content).hide(WindowInsetsCompat.Type.ime());
        back = backAction;
        heading.setText(title);
        content.removeAllViews();
        LinearLayout wrapper = stack();
        if (backAction != null) button(wrapper, "← Назад", backAction);
        wrapper.addView(screen, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(wrapper);
    }

    LinearLayout stack() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    TextView text(LinearLayout target, String value, int size) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextColor(INK);
        label.setTextSize(size);
        label.setPadding(0, dp(6), 0, dp(6));
        target.addView(label, new LinearLayout.LayoutParams(-1, -2));
        return label;
    }

    Button button(LinearLayout parent, String label, Runnable click) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextColor(INK);
        button.setBackgroundTintList(ColorStateList.valueOf(Color.rgb(236, 220, 199)));
        boolean horizontal = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams layout = horizontal
                ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2);
        if (horizontal) layout.setMarginEnd(dp(3));
        parent.addView(button, layout);
        button.setOnClickListener(view -> { if (!busy) click.run(); });
        return button;
    }

    EditText field(LinearLayout parent, String label, Object initial, int inputType) {
        EditText input = new EditText(this);
        TextView caption = text(parent, label, 14);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        input.setSingleLine((inputType & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        input.setInputType(inputType);
        input.setHint(label);
        input.setTextColor(INK);
        input.setText(Objects.toString(initial, ""));
        parent.addView(input, new LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    EditText field(LinearLayout parent, String label, Object initial) {
        return field(parent, label, initial, InputType.TYPE_CLASS_TEXT);
    }

    EditText secret(LinearLayout parent, String label) {
        EditText input = field(parent, label, "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setSaveEnabled(false);
        return input;
    }

    CheckBox check(LinearLayout parent, String label, boolean checked) {
        CheckBox view = new CheckBox(this);
        view.setText(label);
        view.setTextColor(INK);
        view.setChecked(checked);
        parent.addView(view);
        return view;
    }

    Spinner choice(LinearLayout parent, String label, List<String> options, int index) {
        TextView caption = text(parent, label, 14);
        Spinner spinner = new Spinner(this);
        spinner.setId(View.generateViewId());
        caption.setLabelFor(spinner.getId());
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        if (index >= 0 && index < options.size()) spinner.setSelection(index);
        spinner.setMinimumHeight(dp(48));
        parent.addView(spinner, new LinearLayout.LayoutParams(-1, -2));
        return spinner;
    }

    LinearLayout card(LinearLayout parent) {
        LinearLayout card = stack();
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(PAPER);
        shape.setCornerRadius(dp(12));
        card.setBackground(shape);
        card.setPadding(dp(12), dp(6), dp(12), dp(6));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.bottomMargin = dp(8);
        parent.addView(card, layout);
        return card;
    }

    void confirm(String title, String detail, String action, Runnable accept) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(detail)
                .setNegativeButton("Отмена", null).setPositiveButton(action, (dialog, which) -> accept.run()).show();
    }

    void message(String text) {
        new AlertDialog.Builder(this).setMessage(text).setPositiveButton("ОК", null).show();
    }

    void validate(Runnable submit) {
        try {
            submit.run();
        } catch (IllegalArgumentException invalid) {
            message(invalid.getMessage());
        }
    }

    <T> RecyclerView list(List<T> items, java.util.function.BiConsumer<LinearLayout, T> bind) {
        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(new RecyclerView.Adapter<ListHolder>() {
            @Override public ListHolder onCreateViewHolder(ViewGroup parent, int type) {
                LinearLayout row = stack();
                row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                return new ListHolder(row);
            }
            @Override public void onBindViewHolder(ListHolder holder, int position) {
                holder.row.removeAllViews();
                bind.accept(card(holder.row), items.get(position));
            }
            @Override public int getItemCount() { return items.size(); }
        });
        return list;
    }

    private static class ListHolder extends RecyclerView.ViewHolder {
        final LinearLayout row;
        ListHolder(LinearLayout row) { super(row); this.row = row; }
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    static String value(EditText input) { return input.getText().toString().trim(); }
    static String optional(EditText input) { String value = value(input); return value.isEmpty() ? null : value; }
    static String names(Iterable<String> codes) {
        return java.util.stream.StreamSupport.stream(codes.spliterator(), false)
                .map(VinylValidation::label).collect(Collectors.joining(", "));
    }
    static String shown(Object value) { return Objects.toString(value, "—"); }
}
