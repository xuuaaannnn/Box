package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.cache.RoomDataManger;

import org.jetbrains.annotations.NotNull;

public class ConfirmClearDialog extends BaseDialog {
    public ConfirmClearDialog(@NonNull @NotNull Context context, String type) {
        this(context, type, null);
    }

    public ConfirmClearDialog(@NonNull @NotNull Context context, String type, @Nullable Runnable onCleared) {
        super(context);
        setContentView(R.layout.dialog_confirm);
        setCanceledOnTouchOutside(true);
        TextView tvYes = findViewById(R.id.btnConfirm);
        TextView tvNo = findViewById(R.id.btnCancel);

        tvYes.setOnClickListener(v -> {
            if ("Collect".equals(type)) {
                RoomDataManger.deleteVodCollectAll();
            } else if ("History".equals(type)) {
                RoomDataManger.deleteVodRecordAll();
            }
            if (onCleared != null) {
                onCleared.run();
            }
            dismiss();
        });
        tvNo.setOnClickListener(v -> dismiss());
    }
}