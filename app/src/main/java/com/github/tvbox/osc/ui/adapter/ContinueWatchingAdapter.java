package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.util.ImgUtil;

import java.util.ArrayList;

/**
 * Apple TV / Infuse style 16:9 "Continue Watching" (Up Next) card adapter.
 */
public class ContinueWatchingAdapter extends BaseQuickAdapter<VodInfo, BaseViewHolder> {
    private boolean deleteMode = false;

    public ContinueWatchingAdapter() {
        super(R.layout.item_continue_watching, new ArrayList<>());
    }

    public boolean isDeleteMode() {
        return deleteMode;
    }

    public void setDeleteMode(boolean deleteMode) {
        if (this.deleteMode != deleteMode) {
            this.deleteMode = deleteMode;
            notifyDataSetChanged();
        }
    }

    @Override
    protected void convert(BaseViewHolder helper, VodInfo item) {
        FrameLayout tvDel = helper.getView(R.id.delFrameLayout);
        tvDel.setVisibility(deleteMode ? View.VISIBLE : View.GONE);

        helper.setText(R.id.tvName, item.name == null ? "" : item.name);

        TextView tvProgress = helper.getView(R.id.tvProgressNote);
        if (!TextUtils.isEmpty(item.playNote)) {
            tvProgress.setText("继续 · " + item.playNote);
            tvProgress.setVisibility(View.VISIBLE);
        } else {
            tvProgress.setText("继续观看");
            tvProgress.setVisibility(View.VISIBLE);
        }

        ImageView ivThumb = helper.getView(R.id.ivThumb);
        if (!TextUtils.isEmpty(item.pic)) {
            ImgUtil.load(item.pic, ivThumb, 14);
        } else {
            ivThumb.setImageResource(R.drawable.img_loading_placeholder);
        }
    }
}
