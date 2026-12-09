package com.github.tvbox.osc.ui.adapter;

import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.ImgUtil;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.List;

public class SearchAdapter extends BaseQuickAdapter<Movie.Video, BaseViewHolder> {
    public static final String PAYLOAD_SOURCE_COUNT = "source_count";

    public SearchAdapter() {
        super(Hawk.get(HawkConfig.SEARCH_VIEW, 1) == 0 ? R.layout.item_search_lite : R.layout.item_search, new ArrayList<>());
    }

    @Override
    protected void convert(BaseViewHolder helper, Movie.Video item) {
        if (Hawk.get(HawkConfig.SEARCH_VIEW, 1) == 0) {
            String sourceBadge = item.matchedSourceCount > 1
                    ? (item.matchedSourceCount + " 源")
                    : safeSourceName(item.sourceKey);
            helper.setText(R.id.tvName, String.format("%s  %s %s %s",
                    sourceBadge,
                    item.name == null ? "" : item.name,
                    item.type == null ? "" : item.type,
                    item.note == null ? "" : item.note));
        } else {
            helper.setText(R.id.tvName, item.name);
            bindSourceBadge(helper, item);
            boolean hasNote = item.note != null && !item.note.isEmpty();
            helper.setVisible(R.id.tvNote, hasNote);
            if (hasNote) {
                helper.setText(R.id.tvNote, item.note);
            }
            ImageView ivThumb = helper.getView(R.id.ivThumb);
            if (!TextUtils.isEmpty(item.pic)) {
                ImgUtil.load(item.pic, ivThumb, 14);
            } else {
                ivThumb.setImageResource(R.drawable.img_loading_placeholder);
            }
        }
    }

    @Override
    public void onBindViewHolder(@NonNull BaseViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.contains(PAYLOAD_SOURCE_COUNT)) {
            int dataIndex = position - getHeaderLayoutCount();
            if (dataIndex >= 0 && dataIndex < getData().size() && Hawk.get(HawkConfig.SEARCH_VIEW, 1) != 0) {
                bindSourceBadge(holder, getData().get(dataIndex));
                return;
            }
        }
        super.onBindViewHolder(holder, position, payloads);
    }

    private void bindSourceBadge(BaseViewHolder helper, Movie.Video item) {
        TextView tvSite = helper.getView(R.id.tvSite);
        if (tvSite == null) return;
        if (item != null && item.matchedSourceCount > 1) {
            tvSite.setText(item.matchedSourceCount + " 源");
            tvSite.setVisibility(View.VISIBLE);
        } else {
            tvSite.setVisibility(View.GONE);
        }
    }

    private String safeSourceName(String sourceKey) {
        SourceBean source = ApiConfig.get().getSource(sourceKey);
        return source == null || source.getName() == null ? "" : source.getName();
    }
}
