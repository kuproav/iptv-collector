package com.iptvcollector.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Small UI helpers: dialogs, formatting, remote-friendly views. */
public final class Ui {

    public interface TextCallback {
        void onText(String value);
    }

    private Ui() {
    }

    public static void toast(Context c, String message) {
        if (c == null || message == null) {
            return;
        }
        try {
            Toast.makeText(c, message, Toast.LENGTH_LONG).show();
        } catch (Throwable ignored) {
        }
    }

    public static int dp(Context c, int value) {
        return (int) (value * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static String time(long ms) {
        if (ms <= 0) {
            return "никогда";
        }
        SimpleDateFormat fmt = new SimpleDateFormat("dd.MM в HH:mm", Locale.getDefault());
        return fmt.format(new Date(ms));
    }

    public static String timeShort(long ms) {
        if (ms <= 0) {
            return "—";
        }
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(ms));
    }

    /** Large-text input dialog usable with a TV remote and on-screen keyboard. */
    public static void inputDialog(final Activity activity, String title, String initial,
                                   final boolean numeric, final TextCallback callback) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        final EditText input = new EditText(activity);
        input.setText(initial == null ? "" : initial);
        input.setSingleLine(!numeric ? false : true);
        input.setTextSize(18);
        input.setInputType(numeric
                ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        if (!numeric) {
            input.setMinLines(3);
            input.setMaxLines(8);
        }
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);
        box.addView(input);
        AlertDialog.Builder b = new AlertDialog.Builder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        callback.onText(input.getText().toString());
                    }
                })
                .setNegativeButton("Отмена", null);
        AlertDialog d = b.create();
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        d.show();
        input.requestFocus();
    }

    public static void confirm(Activity activity, String title, String message,
                               final Runnable onYes) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Да", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (onYes != null) {
                            onYes.run();
                        }
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    public static void errorDialog(Activity activity, String message) {
        if (activity == null || activity.isFinishing()) {
            return;
        }
        new AlertDialog.Builder(activity)
                .setTitle("Ошибка")
                .setMessage(message)
                .setPositiveButton("OK", null)
                .show();
    }

    public static TextView rowText(Context c, String text, int sizeSp) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setPadding(dp(c, 12), dp(c, 14), dp(c, 12), dp(c, 14));
        tv.setFocusable(false);
        return tv;
    }

    public static View spacer(Context c, int heightDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(c, heightDp)));
        return v;
    }
}
