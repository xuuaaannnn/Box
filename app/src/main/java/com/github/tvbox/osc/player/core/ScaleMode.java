package com.github.tvbox.osc.player.core;

import android.view.View;

/**
 * Video aspect scaling modes and reusable measurement helper shared by all render views.
 */
public final class ScaleMode {
    public static final int DEFAULT = 0;
    public static final int RATIO_16_9 = 1;
    public static final int RATIO_4_3 = 2;
    public static final int MATCH_PARENT = 3;
    public static final int ORIGINAL = 4;
    public static final int CENTER_CROP = 5;

    private ScaleMode() {}

    public static final class MeasureHelper {
        private int videoWidth;
        private int videoHeight;
        private int scaleMode = DEFAULT;
        private int videoRotationDegrees;

        public void setVideoRotation(int degrees) {
            this.videoRotationDegrees = degrees;
        }

        public void setVideoSize(int width, int height) {
            this.videoWidth = width;
            this.videoHeight = height;
        }

        public void setScaleMode(int scaleMode) {
            this.scaleMode = scaleMode;
        }

        public int[] measure(int widthMeasureSpec, int heightMeasureSpec) {
            if (videoRotationDegrees == 90 || videoRotationDegrees == 270) {
                int tmp = widthMeasureSpec;
                widthMeasureSpec = heightMeasureSpec;
                heightMeasureSpec = tmp;
            }
            int width = View.MeasureSpec.getSize(widthMeasureSpec);
            int height = View.MeasureSpec.getSize(heightMeasureSpec);
            if (videoHeight == 0 || videoWidth == 0) {
                return new int[]{width, height};
            }
            switch (scaleMode) {
                case ORIGINAL:
                    width = videoWidth;
                    height = videoHeight;
                    break;
                case RATIO_16_9:
                    if (height > width / 16 * 9) {
                        height = width / 16 * 9;
                    } else {
                        width = height / 9 * 16;
                    }
                    break;
                case RATIO_4_3:
                    if (height > width / 4 * 3) {
                        height = width / 4 * 3;
                    } else {
                        width = height / 3 * 4;
                    }
                    break;
                case MATCH_PARENT:
                    width = widthMeasureSpec;
                    height = heightMeasureSpec;
                    break;
                case CENTER_CROP:
                    if (videoWidth * height > width * videoHeight) {
                        width = height * videoWidth / videoHeight;
                    } else {
                        height = width * videoHeight / videoWidth;
                    }
                    break;
                case DEFAULT:
                default:
                    if (videoWidth * height < width * videoHeight) {
                        width = height * videoWidth / videoHeight;
                    } else if (videoWidth * height > width * videoHeight) {
                        height = width * videoHeight / videoWidth;
                    }
                    break;
            }
            return new int[]{width, height};
        }
    }
}
