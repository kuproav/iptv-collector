package com.iptvcollector.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;

import com.iptvcollector.R;
import com.iptvcollector.core.ServiceControl;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.Source;
import com.iptvcollector.db.SourceCleanup;
import com.iptvcollector.db.SourceDao;
import com.iptvcollector.util.Text;
import com.iptvcollector.util.Urls;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Add / remove / enable playlist sources. */
public class SourcesActivity extends Activity {

    private ListView list;
    private final List<Source> items = new ArrayList<Source>();
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private Adapter adapter;
    private volatile boolean alive;
    private boolean loading;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_sources);
        list = (ListView) findViewById(R.id.list);
        adapter = new Adapter();
        list.setAdapter(adapter);
        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_add).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                addSource();
            }
        });
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position,
                                    long id) {
                if (position >= 0 && position < items.size()) {
                    showOptions(items.get(position));
                }
            }
        });
    }

    private void addSource() {
        Ui.inputDialog(this, getString(R.string.add_source_title), "", false,
                new Ui.TextCallback() {
                    @Override
                    public void onText(String value) {
                        final String url = value == null ? "" : value.trim();
                        if (!Urls.isHttp(url)) {
                            Ui.toast(SourcesActivity.this, getString(R.string.invalid_url));
                            return;
                        }
                        background.execute(new Runnable() {
                            @Override
                            public void run() {
                                SQLiteDatabase db = Db.get(SourcesActivity.this)
                                        .getWritableDatabase();
                                if (SourceDao.byUrl(db, url) != null) {
                                    toast("Такой источник уже есть");
                                    return;
                                }
                                String kind = url.toLowerCase(java.util.Locale.ROOT)
                                        .contains("github.com/") ? "github_repo" : "m3u";
                                SourceDao.insert(db, url, kind, true, 60, false, "", url);
                                ServiceControl.updateNow(SourcesActivity.this);
                                reload();
                            }
                        });
                    }
                });
    }

    private void showOptions(final Source s) {
        final List<String> actions = new ArrayList<String>();
        actions.add(s.enabled ? getString(R.string.disable) : getString(R.string.enable));
        actions.add(getString(R.string.check_now));
        actions.add(getString(R.string.delete));
        String info = s.url + "\n" + (s.channelCount > 0 ? "Каналов: " + s.channelCount + "\n" : "")
                + (Text.isBlank(s.lastError) ? "" : "Последняя ошибка: " + s.lastError + "\n")
                + "Обновлён: " + Ui.time(s.lastSuccess);
        new AlertDialog.Builder(this)
                .setTitle(Text.oneLine(s.displayName(), 70))
                .setMessage(info)
                .setItems(actions.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            background.execute(new Runnable() {
                                @Override
                                public void run() {
                                    SQLiteDatabase db = Db.get(SourcesActivity.this)
                                            .getWritableDatabase();
                                    SourceDao.setEnabled(db, s.id, !s.enabled);
                                    SourceCleanup.markDirty(db);
                                    ServiceControl.tick(SourcesActivity.this);
                                    reload();
                                }
                            });
                        } else if (which == 1) {
                            ServiceControl.updateNow(SourcesActivity.this);
                            Ui.toast(SourcesActivity.this, getString(R.string.update_started));
                        } else if (which == 2) {
                            Ui.confirm(SourcesActivity.this, getString(R.string.confirm_delete_source),
                                    s.url + "\n\nКаналы останутся в базе, но перестанут "
                                            + "обновляться из этого источника.",
                                    new Runnable() {
                                        @Override
                                        public void run() {
                                            background.execute(new Runnable() {
                                                @Override
                                                public void run() {
                                                    SQLiteDatabase db = Db.get(
                                                            SourcesActivity.this)
                                                            .getWritableDatabase();
                                                    SourceDao.delete(db, s.id, true);
                                                    SourceCleanup.markDirty(db);
                                                    ServiceControl.tick(SourcesActivity.this);
                                                    reload();
                                                }
                                            });
                                        }
                                    });
                        }
                    }
                })
                .setNegativeButton(getString(R.string.btn_back), null)
                .show();
    }

    private void toast(String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Ui.toast(SourcesActivity.this, message);
            }
        });
    }

    private void reload() {
        if (loading) {
            return;
        }
        loading = true;
        background.execute(new Runnable() {
            @Override
            public void run() {
                final List<Source> loaded;
                try {
                    SQLiteDatabase db = Db.get(SourcesActivity.this).getReadableDatabase();
                    loaded = SourceDao.all(db);
                } catch (Throwable t) {
                    loading = false;
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        items.clear();
                        items.addAll(loaded);
                        adapter.notifyDataSetChanged();
                        loading = false;
                        list.setSelection(0);
                        list.requestFocus();
                    }
                });
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        alive = true;
        reload();
    }

    @Override
    protected void onPause() {
        alive = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }

    private class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = getLayoutInflater().inflate(R.layout.row_source, parent, false);
            }
            Source s = items.get(position);
            TextView title = (TextView) v.findViewById(R.id.tv_title);
            TextView sub = (TextView) v.findViewById(R.id.tv_sub);
            TextView state = (TextView) v.findViewById(R.id.tv_state);
            title.setText(s.displayName());
            String detail = Text.oneLine(s.url, 90);
            sub.setText(detail);
            sub.setVisibility(detail.equals(title.getText().toString())
                    ? View.GONE : View.VISIBLE);
            StringBuilder sb = new StringBuilder();
            sb.append(s.enabled ? "Включён" : "Отключён");
            if (s.channelCount > 0) {
                sb.append(" • каналов: ").append(s.channelCount);
            }
            if (s.lastFetch > 0) {
                sb.append(" • ").append(Ui.time(s.lastFetch));
            }
            if (!Text.isBlank(s.lastError)) {
                sb.append(" • ошибка: ").append(Text.oneLine(s.lastError, 60));
                state.setTextColor(0xFFEF5350);
            } else {
                state.setTextColor(0xFFA9B7C6);
            }
            state.setText(sb.toString());
            return v;
        }
    }
}
