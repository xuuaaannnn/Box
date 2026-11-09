package com.github.tvbox.osc.subtitle;

import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.subtitle.runtime.AppTaskExecutor;

/**
 * @author AveryZhong.
 */

public class UIRenderTask implements Runnable {
    interface ExecutionGuard {
        boolean canRun(UIRenderTask task);
    }

    private Subtitle mSubtitle;
    private final SubtitleEngine.OnSubtitleChangeListener mOnSubtitleChangeListener;
    private final ExecutionGuard executionGuard;

    public UIRenderTask(final SubtitleEngine.OnSubtitleChangeListener listener,
                        final ExecutionGuard executionGuard) {
        mOnSubtitleChangeListener = listener;
        this.executionGuard = executionGuard;
    }

    @Override
    public void run() {
        if (executionGuard != null && !executionGuard.canRun(this)) return;
        if (mOnSubtitleChangeListener != null) {
            mOnSubtitleChangeListener.onSubtitleChanged(mSubtitle);
        }
    }

    public void execute(final Subtitle subtitle) {
        mSubtitle = subtitle;
        AppTaskExecutor.mainThread().execute(this);
    }

}