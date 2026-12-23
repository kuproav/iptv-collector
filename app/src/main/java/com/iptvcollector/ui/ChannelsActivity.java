package com.iptvcollector.ui;

import android.app.Activity;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import com.iptvcollector.R;
import com.iptvcollector.core.CollectorEngine;
import com.iptvcollector.core.ServiceControl;
import com.iptvcollector.db.ChannelDao;
import com.iptvcollector.db.Db;
import com.iptvcollector.db.KvDao;
import com.iptvcollector.util.Categories;
import com.iptvcollector.util.CuratedCatalogue;
import com.iptvcollector.util.HiddenChannels;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Hide or show single channels and whole shelves on this box. First the list
 * of shelves; OK opens a shelf, whose first row switches all of it.
 */
public class ChannelsActivity extends Activity {

    private static final int COLOR_SHOWN = 0xFF66BB6A;
    private static final int COLOR_HIDDEN = 0xFFEF5350;
    private static final int COLOR_DIM = 0xFFA9B7C6;

    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private final Map<String, List<String>> shelves = new LinkedHashMap<String, List<String>>();
    private final Set<String> working = new HashSet<String>();
    private CuratedCatalogue catalogue;
    private HiddenChannels hidden = HiddenChannels.parse("");
    /** Category key of the open shelf, null while the shelves are listed. */
    private String shelf;
    private boolean loaded;
    private boolean changed;
    private boolean shownAgain;
    private ListView list;
    private TextView title;
    private TextView hint;
    private Adapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_channels);
        title = (TextView) findViewById(R.id.tv_title);
        hint = (TextView) findViewById(R.id.tv_hint);
        list = (ListView) findViewById(R.id.list);
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                click(position);
            }
        });
        load();
    }

    private void load() {
        background.execute(new Runnable() {
            @Override
            public void run() {
                final CuratedCatalogue cat = CuratedCatalogue.load(ChannelsActivity.this);
                final Map<String, List<String>> byShelf = new LinkedHashMap<String, List<String>>();
                for (Categories.Def d : Categories.all()) {
                    byShelf.put(d.key, new ArrayList<String>());
                }
                for (CuratedCatalogue.Entry e : cat.entries()) {
                    byShelf.get(e.category).add(e.name);
                }
                final Set<String> ok = new HashSet<String>();
                final SQLiteDatabase db = Db.get(ChannelsActivity.this).getReadableDatabase();
                Cursor c = null;
                try {
                    c = db.rawQuery("SELECT name,ifnull(tvg_id_base,'') FROM channels"
                            + " WHERE curated=1 AND status=" + ChannelDao.STATUS_OK, null);
                    while (c.moveToNext()) {
                        CuratedCatalogue.Entry e = cat.match(c.getString(0), c.getString(1));
                        if (e != null) {
                            ok.add(e.name);
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (c != null) {
                        c.close();
                    }
                }
                final HiddenChannels stored = HiddenChannels.parse(
                        KvDao.get(db, HiddenChannels.KV, ""));
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        catalogue = cat;
                        for (Map.Entry<String, List<String>> e : byShelf.entrySet()) {
                            if (!e.getValue().isEmpty()) {
                                shelves.put(e.getKey(), e.getValue());
                            }
                        }
                        working.addAll(ok);
                        hidden = stored;
                        loaded = true;
                        open(null, 0);
                    }
                });
            }
        });
    }

    private void open(String category, int row) {
        shelf = category;
        title.setText(category == null ? getString(R.string.channels_title)
                : Categories.title(category));
        hint.setText(category == null ? R.string.channels_hint : R.string.channels_shelf_hint);
        adapter.notifyDataSetChanged();
        list.setSelection(row);
        list.requestFocus();
    }

    private void click(int position) {
        if (!loaded) {
            return;
        }
        if (shelf == null) {
            open(new ArrayList<String>(shelves.keySet()).get(position), 0);
            return;
        }
        List<String> names = shelves.get(shelf);
        if (position == 0) {
            if (visible(shelf) > 0) {
                hidden.hideShelf(shelf);
            } else {
                hidden.showShelf(shelf, names);
                shownAgain = true;
            }
        } else {
            String name = names.get(position - 1);
            if (hidden.hides(shelf, name)) {
                hidden.showChannel(shelf, name, names);
                shownAgain = true;
            } else {
                hidden.hideChannel(name);
            }
        }
        changed = true;
        adapter.notifyDataSetChanged();
        save();
    }

    private int visible(String category) {
        int n = 0;
        for (String name : shelves.get(category)) {
            if (!hidden.hides(category, name)) {
                n++;
            }
        }
        return n;
    }

    /** Saved on every press: the box may be switched off at any moment. */
    private void save() {
        final String text = hidden.serialize();
        background.execute(new Runnable() {
            @Override
            public void run() {
                SQLiteDatabase db = Db.get(ChannelsActivity.this).getWritableDatabase();
                Set<Long> before = CollectorEngine.hiddenIds(db, catalogue,
                        HiddenChannels.parse(KvDao.get(db, HiddenChannels.KV, "")));
                KvDao.put(db, HiddenChannels.KV, text);
                before.removeAll(CollectorEngine.hiddenIds(db, catalogue,
                        HiddenChannels.parse(text)));
                for (Long id : before) {
                    // not checked while hidden: look at it first
                    ChannelDao.touch(db, id.longValue(), 0);
                }
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (shelf != null) {
            // back to the shelves with the focus on the one just left
            open(null, new ArrayList<String>(shelves.keySet()).indexOf(shelf));
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!changed) {
            return;
        }
        final boolean check = shownAgain;
        changed = false;
        shownAgain = false;
        // after the last save, on the same thread
        background.execute(new Runnable() {
            @Override
            public void run() {
                ServiceControl.rebuildPlaylist(getApplicationContext());
                if (check) {
                    ServiceControl.checkCurated(getApplicationContext());
                }
            }
        });
        Ui.toast(this, getString(R.string.channels_saved));
    }

    @Override
    protected void onDestroy() {
        background.shutdown();
        super.onDestroy();
    }

    private class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            if (!loaded) {
                return 0;
            }
            return shelf == null ? shelves.size() : shelves.get(shelf).size() + 1;
        }

        @Override
        public Object getItem(int position) {
            return Integer.valueOf(position);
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
                v.findViewById(R.id.tv_sub).setVisibility(View.GONE);
            }
            TextView name = (TextView) v.findViewById(R.id.tv_title);
            TextView state = (TextView) v.findViewById(R.id.tv_state);
            if (shelf == null) {
                String key = new ArrayList<String>(shelves.keySet()).get(position);
                int total = shelves.get(key).size();
                int shown = visible(key);
                name.setText(Categories.title(key));
                if (shown == 0) {
                    set(state, "Полка скрыта", COLOR_HIDDEN);
                } else if (shown == total) {
                    set(state, "Показаны все • каналов: " + total, COLOR_SHOWN);
                } else {
                    set(state, "Показано " + shown + " из " + total, COLOR_DIM);
                }
                return v;
            }
            if (position == 0) {
                boolean any = visible(shelf) > 0;
                name.setText(any ? "Скрыть всю полку" : "Показать всю полку");
                set(state, any ? "Все каналы полки исчезнут из плейлиста"
                        : "Все каналы полки вернутся", COLOR_DIM);
                return v;
            }
            String channel = shelves.get(shelf).get(position - 1);
            name.setText(channel);
            if (hidden.hides(shelf, channel)) {
                set(state, "Скрыт", COLOR_HIDDEN);
            } else if (working.contains(channel)) {
                set(state, "Показан", COLOR_SHOWN);
            } else {
                set(state, "Показан, но сейчас нет рабочего потока", COLOR_DIM);
            }
            return v;
        }

        private void set(TextView view, String text, int color) {
            view.setText(text);
            view.setTextColor(color);
        }
    }
}
