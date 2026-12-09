package com.github.tvbox.osc.ui.adapter;

import android.view.View;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;

import java.util.ArrayList;

/**
 * @author pj567
 * @date :2020/12/22
 * @description:
 */
public class SeriesFlagAdapter extends BaseQuickAdapter<VodInfo.VodSeriesFlag, BaseViewHolder> {
    public SeriesFlagAdapter() {
        super(R.layout.item_series_flag, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeriesFlag item) {
        TextView tvSeries = helper.getView(R.id.tvSeriesFlag);
        View select = helper.getView(R.id.tvSeriesFlagSelect);
        if (item.selected) {
            select.setVisibility(View.VISIBLE);
        } else {
            select.setVisibility(View.GONE);
        }
        int pos = helper.getAdapterPosition();
        helper.setText(R.id.tvSeriesFlag, formatRouteLabel(item.name, pos));
    }

    private static String formatRouteLabel(String rawName, int position) {
        if (rawName == null || rawName.trim().isEmpty()) {
            return "线路 " + (Math.max(0, position) + 1);
        }
        String trimmed = rawName.trim();
        // If flag contains CJK characters (e.g., "蓝光超清", "官方线路"), keep as-is;
        // replace cryptic crawler codes like "bfzym3u8", "hhyun", "hhm3u8" with clean labels.
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') {
                return trimmed;
            }
        }
        return "线路 " + (Math.max(0, position) + 1);
    }
}