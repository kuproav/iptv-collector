package com.iptvcollector.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import com.iptvcollector.BuildConfig;
import com.iptvcollector.R;
import com.iptvcollector.core.Config;
import com.iptvcollector.core.ServiceControl;

import java.util.ArrayList;
import java.util.List;

/** All tunables, presented as large remote-friendly rows. */
public class SettingsActivity extends Activity {

    private static final int TYPE_NUMBER = 0;
    private static final int TYPE_TOGGLE = 1;
    private static final int TYPE_TEXT = 2;
    private static final int TYPE_ACTION = 3;
    private static final int TYPE_INFO = 4;

    private static final class Row {
        String key;
        String title;
        String value;
        int type;
        int min;
        int max;
    }

    private ListView list;
    private final List<Row> rows = new ArrayList<Row>();
    private Adapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        list = (ListView) findViewById(R.id.list);
        adapter = new Adapter();
        list.setAdapter(adapter);
        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position,
                                    long id) {
                if (position >= 0 && position < rows.size()) {
                    edit(rows.get(position));
                }
            }
        });
    }

    private void reload() {
        rows.clear();
        // The three things done most often sit at the top: no scrolling needed.
        add(TYPE_ACTION, "update_now", "Полное обновление сейчас", "Запустить", 0, 0);
        add(TYPE_ACTION, "check_curated", "Проверить каналы каталога", "Запустить", 0, 0);
        add(TYPE_INFO, "version", "Версия приложения",
                BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")", 0, 0);
        add(TYPE_NUMBER, Config.KEY_REFRESH_HOURS, "Обновление источников, ч",
                String.valueOf(Config.refreshHours(this)), 1, 168);
        add(TYPE_NUMBER, Config.KEY_VALIDATE_HOURS, "Полная проверка каналов, ч",
                String.valueOf(Config.validateHours(this)), 1, 168);
        add(TYPE_NUMBER, Config.KEY_RETRY_HOURS, "Повтор нерабочих каналов, ч",
                String.valueOf(Config.retryHours(this)), 1, 72);
        add(TYPE_NUMBER, Config.KEY_EPG_HOURS, "Обновление телепрограммы, ч",
                String.valueOf(Config.epgHours(this)), 1, 168);
        add(TYPE_NUMBER, Config.KEY_BATCH_VALIDATE, "Каналов проверять за раз",
                String.valueOf(Config.batchValidate(this)), 20, 2000);
        add(TYPE_NUMBER, Config.KEY_BATCH_RETRY, "Нерабочих проверять за раз",
                String.valueOf(Config.batchRetry(this)), 10, 500);
        add(TYPE_NUMBER, Config.KEY_CONCURRENCY, "Одновременных проверок",
                String.valueOf(Config.concurrency(this)), 1, 4);
        add(TYPE_NUMBER, Config.KEY_CONNECT_TIMEOUT, "Таймаут соединения, с",
                String.valueOf(Config.connectTimeoutMs(this) / 1000), 3, 30);
        add(TYPE_NUMBER, Config.KEY_READ_TIMEOUT, "Таймаут чтения, с",
                String.valueOf(Config.readTimeoutMs(this) / 1000), 3, 30);
        add(TYPE_NUMBER, Config.KEY_FAIL_THRESHOLD, "Ошибок до «недоступен»",
                String.valueOf(Config.failThreshold(this)), 3, 10);
        add(TYPE_NUMBER, Config.KEY_MAX_PLAYLIST, "Максимум каналов в плейлисте",
                String.valueOf(Config.maxPlaylist(this)), 10, 5000);
        add(TYPE_NUMBER, Config.KEY_PORT, "Порт локального сервера",
                String.valueOf(Config.port(this)), 1024, 65535);
        add(TYPE_TOGGLE, Config.KEY_INCLUDE_UNAVAILABLE, "Недоступные в плейлисте",
                Config.includeUnavailable(this) ? "Включено" : "Выключено", 0, 0);
        add(TYPE_TOGGLE, Config.KEY_HIDE_FOREIGN, "Чистый лист (только русские)",
                Config.hideForeign(this) ? "Включено" : "Выключено", 0, 0);
        add(TYPE_TOGGLE, Config.KEY_EPG_ENABLED, "Телепрограмма XMLTV (для DRM Play не нужна)",
                Config.epgEnabled(this) ? "Включена: гид 44 МБ раз в сутки" : "Выключена", 0, 0);
        add(TYPE_TEXT, Config.KEY_EPG_SOURCES, "Адреса XMLTV",
                Config.epgSources(this).size() + " шт.", 0, 0);
        add(TYPE_ACTION, "battery", "Работа в фоне (энергосбережение)",
                "Открыть настройки", 0, 0);
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        list.requestFocus();
    }

    private void add(int type, String key, String title, String value, int min, int max) {
        Row r = new Row();
        r.type = type;
        r.key = key;
        r.title = title;
        r.value = value;
        r.min = min;
        r.max = max;
        rows.add(r);
    }

    private void edit(final Row row) {
        if (row.type == TYPE_INFO) {
            return;
        }
        if (row.type == TYPE_ACTION) {
            if ("update_now".equals(row.key)) {
                ServiceControl.updateNow(this);
                Ui.toast(this, getString(R.string.update_started));
            } else if ("check_curated".equals(row.key)) {
                ServiceControl.checkCurated(this);
                Ui.toast(this, getString(R.string.check_curated_started));
            } else if ("battery".equals(row.key)) {
                openBatterySettings();
            }
            return;
        }
        if (row.type == TYPE_TOGGLE) {
            if (Config.KEY_INCLUDE_UNAVAILABLE.equals(row.key)) {
                Config.putBool(this, row.key, !Config.includeUnavailable(this));
            } else if (Config.KEY_HIDE_FOREIGN.equals(row.key)) {
                Config.putBool(this, row.key, !Config.hideForeign(this));
                // playlist content changes with this switch: rebuild promptly
                ServiceControl.updateNow(this);
            } else {
                Config.putBool(this, row.key, !Config.epgEnabled(this));
            }
            Ui.toast(this, getString(R.string.settings_saved));
            reload();
            return;
        }
        if (row.type == TYPE_TEXT) {
            StringBuilder sb = new StringBuilder();
            for (String u : Config.epgSources(this)) {
                sb.append(u).append('\n');
            }
            Ui.inputDialog(this, row.title, sb.toString().trim(), false,
                    new Ui.TextCallback() {
                        @Override
                        public void onText(String value) {
                            Config.setEpgSources(SettingsActivity.this, value);
                            Ui.toast(SettingsActivity.this, getString(R.string.settings_saved));
                            reload();
                        }
                    });
            return;
        }
        Ui.inputDialog(this, row.title, row.value, true, new Ui.TextCallback() {
            @Override
            public void onText(String value) {
                int v;
                try {
                    v = Integer.parseInt(value.trim());
                } catch (Exception e) {
                    Ui.toast(SettingsActivity.this, "Нужно число");
                    return;
                }
                if (v < row.min) {
                    v = row.min;
                }
                if (v > row.max) {
                    v = row.max;
                }
                Config.putInt(SettingsActivity.this, row.key, v);
                if (Config.KEY_PORT.equals(row.key)) {
                    ServiceControl.restartServer(SettingsActivity.this);
                }
                Ui.toast(SettingsActivity.this, getString(R.string.settings_saved));
                reload();
            }
        });
    }

    private void openBatterySettings() {
        try {
            Intent i = new Intent(
                    android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(
                        android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Throwable t2) {
                Ui.errorDialog(this, "Не удалось открыть настройки. Откройте «Настройки → "
                        + "Приложения → IPTV Collector → Батарея» вручную.");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
    }

    private class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = getLayoutInflater().inflate(R.layout.row_simple, parent, false);
            }
            TextView tv = (TextView) v.findViewById(R.id.tv_row);
            Row r = rows.get(position);
            tv.setText(r.title + ":  " + r.value);
            return v;
        }
    }
}
