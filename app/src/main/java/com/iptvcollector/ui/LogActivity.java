package com.iptvcollector.ui;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import com.iptvcollector.R;
import com.iptvcollector.core.Logx;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Technical log, newest first. */
public class LogActivity extends Activity {

    private ListView list;
    private final List<String> lines = new ArrayList<String>();
    private final ExecutorService background = Executors.newSingleThreadExecutor();
    private Adapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_logs);
        list = (ListView) findViewById(R.id.list);
        adapter = new Adapter();
        list.setAdapter(adapter);
        findViewById(R.id.btn_back).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        findViewById(R.id.btn_clear).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                background.execute(new Runnable() {
                    @Override
                    public void run() {
                        Logx.clear(LogActivity.this);
                        loadNow();
                    }
                });
                Ui.toast(LogActivity.this, getString(R.string.cleared));
            }
        });
    }

    private void loadNow() {
        final List<String> loaded = Logx.tail(this, 300);
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                lines.clear();
                lines.addAll(loaded);
                adapter.notifyDataSetChanged();
                list.setSelection(0);
                list.requestFocus();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        background.execute(new Runnable() {
            @Override
            public void run() {
                loadNow();
            }
        });
    }

    @Override
    protected void onDestroy() {
        background.shutdownNow();
        super.onDestroy();
    }

    private class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return lines.size();
        }

        @Override
        public Object getItem(int position) {
            return lines.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = getLayoutInflater().inflate(R.layout.row_log, parent, false);
            }
            TextView tv = (TextView) v.findViewById(R.id.tv_row);
            tv.setText(lines.get(position));
            return v;
        }
    }
}
