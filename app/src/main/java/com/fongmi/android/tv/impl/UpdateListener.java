package com.fongmi.android.tv.impl;

import android.view.View;

public interface UpdateListener {

    void onCancel(View view);

    void onConfirm(View view);

    /** 选择测试包（pre-release）。默认无动作，旧实现不受影响。 */
    default void onTest(View view) {
    }
}
