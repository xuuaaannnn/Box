package com.github.tvbox.osc.ui.adapter;

import android.widget.TextView;

import androidx.core.content.ContextCompat;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;

import java.util.ArrayList;

public class SeriesAdapter extends BaseQuickAdapter<VodInfo.VodSeries, BaseViewHolder> {
    public SeriesAdapter() {
        super(R.layout.item_series, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo.VodSeries item) {
        helper.itemView.setSelected(item.selected);
        TextView tvSeries = helper.getView(R.id.tvSeries);
        tvSeries.setTextColor(ContextCompat.getColorStateList(
                mContext,
                item.selected ? R.color.cinema_episode_active_text : R.color.cinema_btn_text_selector));
        tvSeries.getPaint().setFakeBoldText(item.selected);
        helper.setText(R.id.tvSeries, item.name);
    }
}
