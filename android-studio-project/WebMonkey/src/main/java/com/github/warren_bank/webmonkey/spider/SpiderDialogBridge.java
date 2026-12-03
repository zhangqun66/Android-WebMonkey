package com.github.warren_bank.webmonkey.spider;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.DialogInterface;
import android.os.Bundle;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import com.github.catvod.Runtime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 第 11 期 fix25-dialog：宿主侧对话框桥接，让 py 的 self.dialog /
 * JS 的 this.dialog 能真正弹对话框，而不是抛 NotImplementedError。
 *
 * 合同（照抄 FongMi 新运行时，见 APPLY 文档列出的源文件）：
 *   - FongMi 的 Python 侧是 chaquo/src/main/python/runtime/dialog.py 的
 *     DialogAdapter：show(JSONObject options, Callback callback)，阻塞
 *     工作线程，等用户选完返回 {button, values} 的 JSONObject，取消时
 *     返回 null；close() 关掉。Callback 是嵌套接口，onAction(JSONObject
 *     event) 收 {button, values}，返回更新 dict（或 null）。
 *   - FongMi 的 Java 侧是 catvod/utils/Dialog.java：show 必须在工作线程
 *     调（主线程调抛 IllegalStateException），内部把 options 交给
 *     Runtime.dialog，由 App 注册的 UI 实现（SpiderDialog）弹框。
 *   - 我们宿主没有 com.github.catvod.utils.Dialog（sojar jar 里没有，
 *     用户 tvbox 仓库的旧快照里也没有），所以这里自己实现一个同合同的
 *     桥接，类名是宿主包下的 SpiderDialogBridge。Python 侧的
 *     DialogAdapter（base/net.py）照抄 FongMi 的写法，只把类名换成这个。
 *
 * 线程模型（照抄 FongMi 的 Dialog.java）：
 *   - show() 只能在工作线程调；UI 线程调直接抛错（蜘蛛跑在工作线程，
 *     所以正常调用不会碰到）。
 *   - show() 在工作线程阻塞，用一个 actions 队列跑 callback：UI 线程
 *     按按钮时把 callback 调用排进队列，工作线程取出执行，再把更新贴回
 *     UI 线程。没有 callback 的按钮直接完成。
 *   - 完成（按钮/取消/关闭/Activity 销毁）一律走 complete()，它设
 *     done 并往队列里放一个空操作唤醒工作线程；重复完成是空操作。
 *   - 同一实例同一时间只能有一个 show() 在跑（蜘蛛是单线程的，正常
 *     调用不会重叠；重叠调抛 IllegalStateException）。
 *
 * 对话框本体是平台 android.app.AlertDialog（无 AndroidX、无 Material、
 * 无 Glide、无 view binding），字段与 FongMi 的 SpiderDialog 对齐：
 *   options: title / message / cancelable(默认 true) /
 *     buttons(1-3 个；缺省为 确定+取消）/ inputs。
 *   button: id(必填唯一) / label(必填) / close(默认 true；
 *     false 必须配 callback，否则不关框）/ validate(默认全部输入) /
 *     enabled(默认 true)。
 *   input: name(必填唯一) / type(text|textarea|password|number|
 *     select|multiselect，默认 text) / label(默认 name) /
 *     required(默认 false) / minLength|maxLength /
 *     minItems|maxItems / options(选择类必填，字符串或 {value,label}) /
 *     value(初值) / enabled(默认 true)。
 *   结果：{"button": 按钮 id, "values": {输入名: 值}}；multiselect 的值
 *     是 JSONArray；取消/关闭/Activity 销毁返回 null。
 *   callback 返回的更新 patch 可含：message / values /
 *     inputs([{name, enabled}]) / buttons([{id, enabled}]) /
 *     errors({输入名: 错误文案}，有错就不关框）/ close(默认取按钮的
 *     close)。qrcode/image 不做（FongMi 专属）。
 *
 * Activity 来源：install(Application) 在 App.onCreate 里调一次，
 * 注册 ActivityLifecycleCallbacks，跟踪当前前台 Activity；没有前台
 * Activity 时 show() 抛 IllegalStateException（与 FongMi 的
 * "No Activity available for dialog" 一致）。
 *
 * JS 侧注意：this.dialog 仍是桩。jar 的 QuickJS 上下文是封闭的，
 * 宿主往里面塞不进 Java 绑定，JS 调不到这个桥接（见
 * spider-js-net-shim.js 里 __zakaDialog 的注释与 APPLY 文档）。
 * py 的 self.dialog 是真能用的。
 */
public final class SpiderDialogBridge implements AutoCloseable {

    // ------------------------------------------------------------------
    // 前台 Activity 跟踪（App.onCreate 里 install 一次）
    // ------------------------------------------------------------------

    private static volatile Activity foregroundActivity;
    private static volatile boolean installed;

    /** fix51：给 MusicUiManager 用：取当前前台 Activity；没有前台 Activity、
     *  正在结束或已销毁时返回 null（调用方原样处理，不弹框）。 */
    public static Activity getForegroundActivity() {
        Activity a = foregroundActivity;
        if (a != null && (a.isFinishing() || a.isDestroyed())) return null;
        return a;
    }

    public static void install(Application app) {
        if (installed) return;
        installed = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            }

            public void onActivityStarted(Activity activity) {
            }

            public void onActivityResumed(Activity activity) {
                foregroundActivity = activity;
            }

            public void onActivityPaused(Activity activity) {
                if (foregroundActivity == activity) foregroundActivity = null;
            }

            public void onActivityStopped(Activity activity) {
            }

            public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
            }

            public void onActivityDestroyed(Activity activity) {
                if (foregroundActivity == activity) foregroundActivity = null;
            }
        });
    }

    // ------------------------------------------------------------------
    // 与 FongMi com.github.catvod.utils.Dialog 相同的实例接口
    // ------------------------------------------------------------------

    public interface Callback {
        JSONObject onAction(JSONObject event) throws Exception;
    }

    private final BlockingQueue<Runnable> actions = new LinkedBlockingQueue<Runnable>();
    private final AtomicReference<JSONObject> resultRef = new AtomicReference<JSONObject>();
    private final AtomicReference<Exception> errorRef = new AtomicReference<Exception>();

    private volatile boolean closed;
    private volatile boolean done;
    private volatile boolean showing;

    private Callback callback;
    private AlertDialog dialog;
    private TextView messageView;
    private Map<String, Input> inputs;
    private Map<Integer, ButtonOptions> buttons;

    public JSONObject show(JSONObject options) throws Exception {
        return show(options, null);
    }

    public JSONObject show(final JSONObject options, final Callback callback) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Dialog.show requires a worker thread");
        }
        if (options == null) {
            throw new IllegalArgumentException("Dialog options are required");
        }
        if (closed) {
            throw new IllegalStateException("Dialog owner is closed");
        }
        synchronized (this) {
            if (showing) {
                throw new IllegalStateException("Dialog is already showing");
            }
            showing = true;
        }
        final Activity activity = foregroundActivity;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            synchronized (this) {
                showing = false;
            }
            throw new IllegalStateException("No Activity available for dialog");
        }
        this.callback = callback;
        this.done = false;
        this.resultRef.set(null);
        this.errorRef.set(null);
        this.actions.clear();
        Runtime.run(new Runnable() {
            public void run() {
                try {
                    showOnUiThread(activity, options);
                } catch (Exception e) {
                    completeExceptionally(e);
                }
            }
        });
        try {
            while (!done) {
                Runnable action = actions.take();
                if (!done) action.run();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        } finally {
            synchronized (this) {
                showing = false;
            }
            Runtime.run(new Runnable() {
                public void run() {
                    dismissDialog();
                }
            });
        }
        Exception error = errorRef.get();
        if (error != null) {
            throw error;
        }
        return resultRef.get();
    }

    @Override
    public void close() {
        closed = true;
        Runtime.run(new Runnable() {
            public void run() {
                dismissDialog();
            }
        });
        complete(null, null);
    }

    // ------------------------------------------------------------------
    // 完成路径：任何完成都要唤醒工作线程（往队列里放空操作）
    // ------------------------------------------------------------------

    private synchronized void complete(JSONObject result, Exception error) {
        if (done) return;
        done = true;
        resultRef.set(result);
        errorRef.set(error);
        actions.add(new Runnable() {
            public void run() {
            }
        });
    }

    private void completeExceptionally(Exception error) {
        complete(null, error);
    }

    private void dismissDialog() {
        if (dialog != null) {
            try {
                dialog.dismiss();
            } catch (Exception e) {
                // already gone
            }
            dialog = null;
        }
    }

    // ------------------------------------------------------------------
    // UI 线程：建框
    // ------------------------------------------------------------------

    private void showOnUiThread(Activity activity, JSONObject options) throws Exception {
        if (done) return;
        inputs = new LinkedHashMap<String, Input>();
        buttons = new LinkedHashMap<Integer, ButtonOptions>();
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        String title = options.optString("title", "");
        if (title != null && title.length() > 0) {
            builder.setTitle(title);
        }
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp2px(activity, 20);
        content.setPadding(pad, dp2px(activity, 8), pad, dp2px(activity, 8));
        messageView = new TextView(activity);
        String message = options.optString("message", "");
        messageView.setText(message == null ? "" : message);
        messageView.setVisibility(message == null || message.length() == 0 ? View.GONE : View.VISIBLE);
        content.addView(messageView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        JSONArray inputArray = options.has("inputs") ? options.getJSONArray("inputs") : null;
        if (inputArray != null) {
            for (int i = 0; i < inputArray.length(); i++) {
                addInput(activity, content, inputArray.getJSONObject(i));
            }
        }
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        builder.setView(scroll);
        JSONArray buttonArray = options.has("buttons") ? options.getJSONArray("buttons") : null;
        bindButtons(builder, buttonArray);
        dialog = builder.create();
        boolean cancelable = options.optBoolean("cancelable", true);
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface d) {
                complete(null, null);
            }
        });
        dialog.setOnCancelListener(new DialogInterface.OnCancelListener() {
            public void onCancel(DialogInterface d) {
                complete(null, null);
            }
        });
        dialog.show();
        for (Map.Entry<Integer, ButtonOptions> entry : buttons.entrySet()) {
            final int which = entry.getKey().intValue();
            final ButtonOptions opt = entry.getValue();
            Button view = dialog.getButton(which);
            if (view != null) {
                view.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        onButton(which, opt);
                    }
                });
            }
        }
    }

    private void bindButtons(AlertDialog.Builder builder, JSONArray buttonArray) throws Exception {
        if (buttonArray == null) {
            ButtonOptions ok = new ButtonOptions("ok", "确定", true, null, true, false);
            buttons.put(Integer.valueOf(DialogInterface.BUTTON_POSITIVE), ok);
            builder.setPositiveButton("确定", null);
            ButtonOptions cancel = new ButtonOptions("cancel", "取消", true, null, true, true);
            buttons.put(Integer.valueOf(DialogInterface.BUTTON_NEGATIVE), cancel);
            builder.setNegativeButton("取消", null);
            return;
        }
        if (buttonArray.length() < 1 || buttonArray.length() > 3) {
            throw new IllegalArgumentException("Dialog requires 1 to 3 buttons");
        }
        int[] whichs = new int[]{
                DialogInterface.BUTTON_POSITIVE,
                DialogInterface.BUTTON_NEGATIVE,
                DialogInterface.BUTTON_NEUTRAL
        };
        Set<String> ids = new HashSet<String>();
        for (int i = 0; i < buttonArray.length(); i++) {
            JSONObject b = buttonArray.getJSONObject(i);
            String id = b.getString("id");
            String label = b.getString("label");
            if (id == null || id.length() == 0 || label == null || label.length() == 0 || !ids.add(id)) {
                throw new IllegalArgumentException("Dialog buttons require unique ids and nonempty labels");
            }
            boolean close = b.optBoolean("close", true);
            if (!close && callback == null) {
                throw new IllegalArgumentException("Nonclosing dialog buttons require callback");
            }
            Set<String> validate = null;
            if (b.has("validate")) {
                validate = new HashSet<String>();
                JSONArray v = b.getJSONArray("validate");
                for (int j = 0; j < v.length(); j++) {
                    validate.add(v.getString(j));
                }
            }
            boolean enabled = b.optBoolean("enabled", true);
            ButtonOptions opt = new ButtonOptions(id, label, close, validate, enabled, false);
            int which = whichs[i];
            buttons.put(Integer.valueOf(which), opt);
            if (which == DialogInterface.BUTTON_POSITIVE) {
                builder.setPositiveButton(label, null);
            } else if (which == DialogInterface.BUTTON_NEGATIVE) {
                builder.setNegativeButton(label, null);
            } else {
                builder.setNeutralButton(label, null);
            }
        }
    }

    // ------------------------------------------------------------------
    // UI 线程：输入控件
    // ------------------------------------------------------------------

    private void addInput(Activity activity, LinearLayout content, JSONObject field) throws Exception {
        String name = field.getString("name");
        if (name == null || name.length() == 0 || inputs.containsKey(name)) {
            throw new IllegalArgumentException("Dialog input names must be nonempty and unique");
        }
        String type = field.optString("type", "text");
        String label = field.optString("label", name);
        boolean multiple = "multiselect".equals(type);
        TextView labelView = new TextView(activity);
        labelView.setText(label);
        content.addView(labelView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Input input;
        if ("select".equals(type)) {
            List<Choice> choices = readChoices(field.getJSONArray("options"));
            Spinner spinner = new Spinner(activity);
            ArrayAdapter<String> adapter = new ArrayAdapter<String>(
                    activity, android.R.layout.simple_spinner_item);
            for (Choice c : choices) {
                adapter.add(c.label);
            }
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
            content.addView(spinner, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            input = new Input(name, type, false, 0, Integer.MAX_VALUE, choices, false, spinner, null);
        } else if (multiple) {
            List<Choice> choices = readChoices(field.getJSONArray("options"));
            LinearLayout boxLayout = new LinearLayout(activity);
            boxLayout.setOrientation(LinearLayout.VERTICAL);
            List<CheckBox> boxes = new ArrayList<CheckBox>();
            for (Choice c : choices) {
                CheckBox box = new CheckBox(activity);
                box.setText(c.label);
                boxLayout.addView(box);
                boxes.add(box);
            }
            content.addView(boxLayout, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            input = new Input(name, type, false, 0, Integer.MAX_VALUE, choices, true, null, boxes);
        } else {
            EditText edit = new EditText(activity);
            edit.setInputType(inputTypeFor(type));
            if ("textarea".equals(type)) {
                edit.setSingleLine(false);
                edit.setMinLines(3);
            } else {
                edit.setSingleLine(true);
            }
            content.addView(edit, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            input = new Input(name, type, false, 0, Integer.MAX_VALUE, null, false, null, null);
            input.edit = edit;
        }
        TextView errorView = new TextView(activity);
        errorView.setTextColor(0xFFFF0000);
        errorView.setVisibility(View.GONE);
        content.addView(errorView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        input.errorView = errorView;
        boolean required = field.optBoolean("required", false);
        int min = field.optInt(multiple ? "minItems" : "minLength", 0);
        int max = field.optInt(multiple ? "maxItems" : "maxLength", Integer.MAX_VALUE);
        if (max < min) {
            throw new IllegalArgumentException("Invalid dialog input limits");
        }
        input.required = required;
        input.min = min;
        input.max = max;
        input.enabled = field.optBoolean("enabled", true);
        input.setEnabled(input.enabled);
        Object initial = multiple ? new JSONArray() : "";
        if (field.has("value")) {
            initial = field.get("value");
        }
        input.checkValue(initial);
        input.setValue(initial);
        inputs.put(name, input);
    }

    private int inputTypeFor(String type) {
        if ("password".equals(type)) {
            return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        }
        if ("number".equals(type)) {
            return InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL;
        }
        if ("textarea".equals(type)) {
            return InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE;
        }
        if ("text".equals(type)) {
            return InputType.TYPE_CLASS_TEXT;
        }
        throw new IllegalArgumentException("Unknown dialog input type: " + type);
    }

    private List<Choice> readChoices(JSONArray options) throws Exception {
        if (options == null) {
            throw new IllegalArgumentException("Dialog select options are required");
        }
        List<Choice> choices = new ArrayList<Choice>();
        for (int i = 0; i < options.length(); i++) {
            Object o = options.get(i);
            if (o instanceof String) {
                choices.add(new Choice((String) o, (String) o));
            } else if (o instanceof JSONObject) {
                JSONObject j = (JSONObject) o;
                String value = j.getString("value");
                String label = j.optString("label", value);
                choices.add(new Choice(value, label));
            } else {
                throw new IllegalArgumentException("Dialog select options must be strings or {value,label} objects");
            }
        }
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("Dialog select options must not be empty");
        }
        return choices;
    }

    // ------------------------------------------------------------------
    // UI 线程：按钮点击 / 校验 / 事件
    // ------------------------------------------------------------------

    private void onButton(final int which, final ButtonOptions button) {
        if (done || !button.enabled) return;
        if (button.isCancel) {
            complete(null, null);
            dismissDialog();
            return;
        }
        try {
            if (!validateInputs(button)) return;
            final String event = inputEvent(button.id);
            if (callback == null) {
                complete(new JSONObject(event), null);
                dismissDialog();
            } else {
                setBusy(true, which);
                actions.add(new Runnable() {
                    public void run() {
                        invokeCallback(which, button, event);
                    }
                });
            }
        } catch (Exception e) {
            completeExceptionally(e);
            dismissDialog();
        }
    }

    private boolean validateInputs(ButtonOptions button) throws Exception {
        boolean ok = true;
        if (button.validate == null) {
            for (Input input : inputs.values()) {
                if (!input.validate()) ok = false;
            }
        } else {
            for (String name : button.validate) {
                Input input = inputs.get(name);
                if (input == null) {
                    throw new IllegalArgumentException("Unknown dialog input: " + name);
                }
                if (!input.validate()) ok = false;
            }
        }
        return ok;
    }

    private String inputEvent(String buttonId) throws Exception {
        JSONObject values = new JSONObject();
        for (Map.Entry<String, Input> e : inputs.entrySet()) {
            values.put(e.getKey(), e.getValue().value());
        }
        return new JSONObject().put("button", buttonId).put("values", values).toString();
    }

    // ------------------------------------------------------------------
    // 工作线程：调 spider 的 callback；UI 线程：贴回更新
    // ------------------------------------------------------------------

    private void invokeCallback(final int which, final ButtonOptions button, final String event) {
        if (done) return;
        try {
            JSONObject update = callback.onAction(new JSONObject(event));
            final String updateText = (update == null) ? null : update.toString();
            Runtime.run(new Runnable() {
                public void run() {
                    if (done) return;
                    try {
                        applyUpdate(which, button, updateText);
                    } catch (Exception e) {
                        completeExceptionally(e);
                        dismissDialog();
                    }
                }
            });
        } catch (Exception e) {
            final Exception err = e;
            Runtime.run(new Runnable() {
                public void run() {
                    completeExceptionally(err);
                    dismissDialog();
                }
            });
        }
    }

    private void applyUpdate(int which, ButtonOptions button, String updateText) throws Exception {
        JSONObject patch = (updateText == null) ? new JSONObject() : new JSONObject(updateText);
        if (patch.has("message")) {
            String m = patch.optString("message", "");
            messageView.setText(m);
            messageView.setVisibility(m.length() == 0 ? View.GONE : View.VISIBLE);
        }
        if (patch.has("values")) {
            applyValues(patch.getJSONObject("values"));
        }
        applyEnabled(patch);
        setBusy(false, which);
        boolean invalid = applyErrors(patch.has("errors") ? patch.getJSONObject("errors") : null);
        boolean close = patch.optBoolean("close", button.close);
        if (close && !invalid) {
            complete(new JSONObject(inputEvent(button.id)), null);
            dismissDialog();
        }
    }

    private void applyValues(JSONObject values) throws Exception {
        if (values == null) return;
        Map<Input, Object> updates = new LinkedHashMap<Input, Object>();
        Iterator<String> keys = values.keys();
        while (keys.hasNext()) {
            String name = keys.next();
            Input input = inputs.get(name);
            if (input == null) {
                throw new IllegalArgumentException("Unknown dialog input: " + name);
            }
            Object v = values.get(name);
            input.checkValue(v);
            updates.put(input, v);
        }
        for (Map.Entry<Input, Object> e : updates.entrySet()) {
            e.getKey().setValue(e.getValue());
        }
    }

    private void applyEnabled(JSONObject patch) throws Exception {
        if (patch.has("inputs")) {
            JSONArray arr = patch.getJSONArray("inputs");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject f = arr.getJSONObject(i);
                String name = f.getString("name");
                Input input = inputs.get(name);
                if (input == null) {
                    throw new IllegalArgumentException("Unknown dialog input: " + name);
                }
                input.setEnabled(f.optBoolean("enabled", input.enabled));
            }
        }
        if (patch.has("buttons")) {
            JSONArray arr = patch.getJSONArray("buttons");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject b = arr.getJSONObject(i);
                String id = b.getString("id");
                ButtonOptions opt = findButton(id);
                if (opt == null) {
                    throw new IllegalArgumentException("Unknown dialog button: " + id);
                }
                opt.enabled = b.optBoolean("enabled", opt.enabled);
                for (Map.Entry<Integer, ButtonOptions> e : buttons.entrySet()) {
                    if (e.getValue() == opt) {
                        Button view = dialog.getButton(e.getKey().intValue());
                        if (view != null) view.setEnabled(opt.enabled);
                    }
                }
            }
        }
    }

    private boolean applyErrors(JSONObject errors) throws Exception {
        if (errors == null) return false;
        boolean invalid = false;
        Iterator<String> keys = errors.keys();
        while (keys.hasNext()) {
            String name = keys.next();
            Input input = inputs.get(name);
            if (input == null) {
                throw new IllegalArgumentException("Unknown dialog input: " + name);
            }
            String msg = errors.optString(name, "");
            input.setError(msg);
            if (msg != null && msg.length() > 0) invalid = true;
        }
        return invalid;
    }

    private ButtonOptions findButton(String id) {
        for (ButtonOptions opt : buttons.values()) {
            if (opt.id.equals(id)) return opt;
        }
        return null;
    }

    private void setBusy(boolean busy, int which) {
        for (Map.Entry<Integer, ButtonOptions> e : buttons.entrySet()) {
            Button view = dialog.getButton(e.getKey().intValue());
            if (view != null) view.setEnabled(!busy && e.getValue().enabled);
        }
        for (Input input : inputs.values()) {
            input.setEnabled(!busy && input.enabled);
        }
        Button pressed = dialog.getButton(which);
        if (pressed != null) {
            pressed.setText(busy ? "请稍候…" : buttons.get(Integer.valueOf(which)).label);
        }
    }

    private int dp2px(Activity activity, int dp) {
        float density = activity.getResources().getDisplayMetrics().density;
        return (int) (dp * density + 0.5f);
    }

    // ------------------------------------------------------------------
    // 内部结构
    // ------------------------------------------------------------------

    private static final class ButtonOptions {
        final String id;
        final String label;
        final boolean close;
        final Set<String> validate;
        final boolean isCancel;
        boolean enabled;

        ButtonOptions(String id, String label, boolean close, Set<String> validate, boolean enabled, boolean isCancel) {
            this.id = id;
            this.label = label;
            this.close = close;
            this.validate = validate;
            this.enabled = enabled;
            this.isCancel = isCancel;
        }
    }

    private static final class Choice {
        final String value;
        final String label;

        Choice(String value, String label) {
            this.value = value;
            this.label = label;
        }
    }

    private static final class Input {
        final String name;
        final String type;
        final List<Choice> choices;
        final boolean multiple;
        final Spinner spinner;
        final List<CheckBox> boxes;
        boolean required;
        int min;
        int max;
        boolean enabled;
        EditText edit;
        TextView errorView;

        Input(String name, String type, boolean required, int min, int max,
              List<Choice> choices, boolean multiple, Spinner spinner, List<CheckBox> boxes) {
            this.name = name;
            this.type = type;
            this.required = required;
            this.min = min;
            this.max = max;
            this.choices = choices;
            this.multiple = multiple;
            this.spinner = spinner;
            this.boxes = boxes;
            this.enabled = true;
        }

        Object value() throws Exception {
            if (multiple) {
                JSONArray arr = new JSONArray();
                for (int i = 0; i < boxes.size(); i++) {
                    if (boxes.get(i).isChecked()) arr.put(choices.get(i).value);
                }
                return arr;
            }
            if (spinner != null) {
                int pos = spinner.getSelectedItemPosition();
                if (pos < 0 || pos >= choices.size()) return "";
                return choices.get(pos).value;
            }
            return edit.getText().toString();
        }

        void setValue(Object v) throws Exception {
            if (multiple) {
                setChecked(readChecked(v));
            } else if (spinner != null) {
                Choice choice = getChoice((String) v);
                spinner.setSelection(choice == null ? 0 : choices.indexOf(choice));
            } else {
                edit.setText((String) v);
            }
            setError(null);
        }

        void checkValue(Object v) throws Exception {
            if (multiple) {
                readChecked(v);
                return;
            }
            if (!(v instanceof String)) {
                throw new IllegalArgumentException("Dialog input values must be strings");
            }
            if (spinner != null) {
                getChoice((String) v);
            }
        }

        Choice getChoice(String value) {
            if (value == null || value.length() == 0) return null;
            for (Choice c : choices) {
                if (c.value.equals(value)) return c;
            }
            throw new IllegalArgumentException("Unknown dialog select value: " + value);
        }

        List<String> readChecked(Object v) throws Exception {
            if (!(v instanceof JSONArray)) {
                throw new IllegalArgumentException("Dialog multiselect values must be string arrays");
            }
            JSONArray arr = (JSONArray) v;
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < arr.length(); i++) {
                Object o = arr.get(i);
                if (!(o instanceof String) || ((String) o).length() == 0 || !seen.add((String) o)) {
                    throw new IllegalArgumentException("Dialog multiselect values must be unique option strings");
                }
                getChoice((String) o);
            }
            List<String> out = new ArrayList<String>();
            for (Choice c : choices) {
                if (seen.contains(c.value)) out.add(c.value);
            }
            return out;
        }

        void setChecked(List<String> values) {
            for (int i = 0; i < boxes.size(); i++) {
                boxes.get(i).setChecked(values.contains(choices.get(i).value));
            }
            setError(null);
        }

        void setEnabled(boolean e) {
            enabled = e;
            if (edit != null) edit.setEnabled(e);
            if (spinner != null) spinner.setEnabled(e);
            if (boxes != null) {
                for (CheckBox b : boxes) b.setEnabled(e);
            }
        }

        void setError(String msg) {
            if (errorView != null) {
                if (msg == null || msg.length() == 0) {
                    errorView.setVisibility(View.GONE);
                    errorView.setText("");
                } else {
                    errorView.setText(msg);
                    errorView.setVisibility(View.VISIBLE);
                }
            }
            if (edit != null) edit.setError(msg);
        }

        boolean validate() throws Exception {
            String err = null;
            if (multiple) {
                int n = 0;
                for (CheckBox b : boxes) {
                    if (b.isChecked()) n++;
                }
                if (required && n == 0) {
                    err = "此项为必填";
                } else if (n > 0 && n < min) {
                    err = "最少选择 " + min + " 项";
                } else if (n > max) {
                    err = "最多选择 " + max + " 项";
                }
            } else if (spinner != null) {
                String v = (String) value();
                if (required && v.length() == 0) {
                    err = "此项为必填";
                }
            } else {
                String v = edit.getText().toString();
                int len = v.codePointCount(0, v.length());
                if (required && len == 0) {
                    err = "此项为必填";
                } else if (len > 0 && len < min) {
                    err = "最少 " + min + " 个字符";
                } else if (len > max) {
                    err = "最多 " + max + " 个字符";
                }
            }
            setError(err);
            return err == null;
        }
    }
}
