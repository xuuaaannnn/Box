package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;

import java.util.ArrayList;

/**
 * Unified playback route chip adapter rendering ranked routes ("线路 1 / 线路 2 · 4K / 线路 3 · 超清")
 * with zero site/provider jargon.
 */
public class SeriesFlagAdapter extends BaseQuickAdapter<VodInfo.VodSeriesFlag, BaseViewHolder> {
    public SeriesFlagAdapter() {
        super(R.layout.item_series_flag, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeriesFlag item) {
        View root = helper.itemView;
        TextView tvSeries = helper.getView(R.id.tvSeriesFlag);
        View select = helper.getView(R.id.tvSeriesFlagSelect);
        root.setSelected(item.selected);
        if (select != null) {
            select.setVisibility(item.selected ? View.VISIBLE : View.GONE);
        }
        int pos = helper.getAdapterPosition();
        String label = "线路 " + (Math.max(0, pos) + 1);
        if (!TextUtils.isEmpty(item.qualityBadge)) {
            label = label + " · " + item.qualityBadge;
        }
        tvSeries.setText(label);
    }
}
