package com.github.tvbox.osc.ui.adapter;

import android.widget.TextView;

import androidx.core.content.ContextCompat;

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
public class SeriesAdapter extends BaseQuickAdapter<VodInfo.VodSeries, BaseViewHolder> {
    public SeriesAdapter() {
        super(R.layout.item_series, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeries item) {
        TextView tvSeries = helper.getView(R.id.tvSeries);
        if (item.selected) {
            tvSeries.setTextColor(ContextCompat.getColor(mContext, R.color.cinema_badge_gold));
            tvSeries.getPaint().setFakeBoldText(true);
        } else {
            tvSeries.setTextColor(ContextCompat.getColor(mContext, R.color.cinema_text_primary));
            tvSeries.getPaint().setFakeBoldText(false);
        }
        helper.setText(R.id.tvSeries, item.name);
    }
}