package com.fongmi.android.tv.ui.dialog;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewbinding.ViewBinding;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.DialogSiteBinding;
import com.fongmi.android.tv.impl.SiteListener;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.ui.adapter.SiteAdapter;
import com.fongmi.android.tv.ui.custom.SpaceItemDecoration;
import com.fongmi.android.tv.utils.ResUtil;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

// 快速打开路径（第三轮）：前两轮（固定高度/showNow、webhtv 壳先行+分批 bind）仍慢，
// 复查发现：(1) 空壳无背景+透明窗口+宽度打开后才变，壳弹了也看不见，用户感知
// 等于等列表；(2) preDraw->post 两跳帧等待才填列表；(3) 打开后 scrollToPosition
// 到当前爬虫触发第二次布局/bind；(4) 每次新建 LayoutManager/Decoration。
// 本轮：HomeActivity 空闲时 preload() 预建 binding+adapter+LayoutManager 并缓存复用，
// show 时只剩建 Dialog+挂已备好的视图；窗口尺寸/背景/动画在 show 前定死；
// 当前爬虫位置用 scrollToPositionWithOffset 在 show 前定位，不再二次布局。
public class SiteDialog extends BaseAlertDialog implements SiteAdapter.OnClickListener {

    private static final int GRID_COUNT = 10;

    // 预加载缓存：binding/adapter/LayoutManager 只建一次，show 时直接复用。
    // adapter 的点击转发给当前打开的 SiteDialog 实例。
    private static DialogSiteBinding cachedBinding;
    private static SiteAdapter cachedAdapter;
    private static RecyclerView.ItemDecoration cachedDecoration;
    private static FragmentActivity cachedActivity;
    private static String cachedKey;
    private static SiteDialog current;

    private RecyclerView.ItemDecoration decoration;
    private DialogSiteBinding binding;
    private FragmentActivity activity;
    private Dialog directDialog;
    private SiteListener listener;
    private SiteAdapter adapter;
    private boolean action;
    private int type;

    public static SiteDialog create() {
        return new SiteDialog();
    }

    public SiteDialog search() {
        type = 1;
        return this;
    }

    public SiteDialog action() {
        action = true;
        return this;
    }

    public void show(FragmentActivity activity) {
        this.activity = activity;
        if (activity instanceof SiteListener) listener = (SiteListener) activity;
        if (activity.isFinishing() || activity.isDestroyed()) return;
        showDirect(activity);
    }

    // 兼容旧调用点。
    public void showNow(FragmentActivity activity) {
        show(activity);
    }

    private static String cacheKey() {
        int visible = 0;
        for (Site site : VodConfig.get().getSites()) if (!site.isHide()) visible++;
        return VodConfig.getUrl() + "|" + visible + "|" + Setting.getSiteMode();
    }

    // 空闲时预建弹窗视图与列表，点开时不再 inflate/建 adapter/建 LayoutManager。
    public static void preload(FragmentActivity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (VodConfig.get().getSites().isEmpty()) return;
        String key = cacheKey();
        if (cachedBinding != null && cachedActivity == activity && key.equals(cachedKey)) return;
        releaseCache();
        cachedActivity = activity;
        cachedKey = key;
        cachedBinding = DialogSiteBinding.inflate(activity.getLayoutInflater());
        cachedBinding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_site_dialog);
        cachedAdapter = new SiteAdapter(item -> {
            if (current != null) current.onItemClick(item);
        });
        cachedBinding.recycler.setHasFixedSize(true);
        cachedBinding.recycler.setItemAnimator(null);
        cachedBinding.recycler.setAdapter(cachedAdapter);
        int count = countOf(cachedAdapter);
        cachedBinding.recycler.addItemDecoration(cachedDecoration = new SpaceItemDecoration(count, 16));
        cachedBinding.recycler.setLayoutManager(new GridLayoutManager(activity, count));
        bindCachedEvents();
    }

    public static void releaseCache() {
        cachedBinding = null;
        cachedAdapter = null;
        cachedDecoration = null;
        cachedActivity = null;
        cachedKey = null;
    }

    private static void bindCachedEvents() {
        cachedBinding.mode.setOnClickListener(v -> {
            if (current != null) current.onMode(v);
        });
        cachedBinding.select.setOnClickListener(v -> {
            if (cachedAdapter != null) cachedAdapter.selectAll();
        });
        cachedBinding.cancel.setOnClickListener(v -> {
            if (cachedAdapter != null) cachedAdapter.cancelAll();
        });
        cachedBinding.search.setOnClickListener(v -> {
            if (current != null) current.setType(v.isSelected() ? 0 : 1);
        });
        cachedBinding.change.setOnClickListener(v -> {
            if (current != null) current.setType(v.isSelected() ? 0 : 2);
        });
    }

    private static boolean listOf(SiteAdapter adapter) {
        return Setting.getSiteMode() == 0 || adapter.getTotalCount() < GRID_COUNT;
    }

    private static int countOf(SiteAdapter adapter) {
        return listOf(adapter) ? 1 : Math.clamp((int) Math.ceil((double) adapter.getTotalCount() / GRID_COUNT), 2, 3);
    }

    private boolean list() {
        return adapter == null || listOf(adapter);
    }

    private int getCount() {
        return adapter == null ? 1 : countOf(adapter);
    }

    private int getIcon() {
        return list() ? com.fongmi.android.tv.R.drawable.ic_site_grid : com.fongmi.android.tv.R.drawable.ic_site_list;
    }

    private float getWidth() {
        return 0.4f + (getCount() - 1) * 0.2f;
    }

    @Override
    protected ViewBinding getBinding() {
        return binding = DialogSiteBinding.inflate(getLayoutInflater());
    }

    @Override
    protected MaterialAlertDialogBuilder getBuilder() {
        return builder().setView(getBinding().getRoot());
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Dialog dialog = new Dialog(requireActivity());
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(getBinding().getRoot());
        initView();
        initEvent();
        return dialog;
    }

    private void showDirect(FragmentActivity activity) {
        preload(activity);
        current = this;
        binding = cachedBinding;
        adapter = cachedAdapter;
        decoration = cachedDecoration;
        if (binding == null || adapter == null || adapter.getTotalCount() == 0) return;
        binding.action.setVisibility(action ? View.VISIBLE : View.GONE);
        setType(type);
        setMode();
        View root = binding.getRoot();
        if (root.getParent() instanceof ViewGroup) ((ViewGroup) root.getParent()).removeView(root);
        directDialog = new Dialog(activity);
        directDialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        directDialog.setContentView(root);
        // 尺寸/背景/动画在 show 前定死，避免打开后 resize 与动画已启动。
        applyWindow(directDialog.getWindow());
        // show 前定位到当前爬虫（可见列表下标），不再打开后 scrollToPosition 二次布局。
        int home = homeVisibleIndex();
        if (binding.recycler.getLayoutManager() instanceof GridLayoutManager && home > 0) {
            ((GridLayoutManager) binding.recycler.getLayoutManager()).scrollToPositionWithOffset(home, 0);
        }
        directDialog.setOnDismissListener(d -> {
            directDialog = null;
            binding = null;
            adapter = null;
            this.activity = null;
            if (current == this) current = null;
        });
        directDialog.show();
        binding.recycler.post(() -> {
            if (binding == null) return;
            RecyclerView.ViewHolder holder = binding.recycler.findViewHolderForAdapterPosition(Math.max(home, 0));
            if (holder != null) holder.itemView.requestFocus();
            else binding.recycler.requestFocus();
        });
    }

    private int homeVisibleIndex() {
        if (adapter == null) return 0;
        Site home = VodConfig.get().getHome();
        if (home == null) return 0;
        java.util.List<Site> items = adapter.getItems();
        for (int i = 0; i < items.size(); i++) if (home.getKey().equals(items.get(i).getKey())) return i;
        return 0;
    }

    @Override
    protected void initView() {
        binding.getRoot().setBackgroundResource(com.fongmi.android.tv.R.drawable.shape_site_dialog);
        if (action) binding.action.setVisibility(View.VISIBLE);
        adapter = new SiteAdapter(this);
        if (adapter.getTotalCount() == 0) {
            dismiss();
            return;
        }
        setType(type);
        setRecyclerView();
        setMode();
        setWidth();
    }

    @Override
    protected void initEvent() {
        binding.mode.setOnClickListener(this::onMode);
        binding.select.setOnClickListener(v -> {
            if (adapter != null) adapter.selectAll();
        });
        binding.cancel.setOnClickListener(v -> {
            if (adapter != null) adapter.cancelAll();
        });
        binding.search.setOnClickListener(v -> setType(v.isSelected() ? 0 : 1));
        binding.change.setOnClickListener(v -> setType(v.isSelected() ? 0 : 2));
    }

    private void setRecyclerView() {
        if (binding.recycler.getAdapter() == null) binding.recycler.setAdapter(adapter);
        binding.recycler.setHasFixedSize(true);
        binding.recycler.setItemAnimator(null);
        if (decoration != null) binding.recycler.removeItemDecoration(decoration);
        binding.recycler.addItemDecoration(decoration = new SpaceItemDecoration(getCount(), 16));
        binding.recycler.setLayoutManager(new GridLayoutManager(getDialogActivity(), getCount()));
    }

    private void setType(int type) {
        binding.search.setSelected(type == 1);
        binding.change.setSelected(type == 2);
        binding.select.setClickable(type > 0);
        binding.cancel.setClickable(type > 0);
        this.type = type;
        if (adapter != null) adapter.setType(type);
    }

    private void setMode() {
        if (adapter == null) return;
        if (adapter.getTotalCount() < GRID_COUNT) Setting.putSiteMode(0);
        binding.mode.setEnabled(adapter.getTotalCount() >= GRID_COUNT);
        binding.mode.setImageResource(getIcon());
    }

    private void setWidth() {
        setWidth(getWidth());
    }

    private void onMode(View view) {
        Setting.putSiteMode(Math.abs(Setting.getSiteMode() - 1));
        if (adapter != null) adapter.refreshSiteMode();
        setRecyclerView();
        if (binding == cachedBinding) {
            cachedDecoration = decoration;
            cachedKey = cacheKey();
        }
        setMode();
        if (directDialog != null) applyWindow(directDialog.getWindow());
        else setWidth();
    }

    private FragmentActivity getDialogActivity() {
        return activity != null ? activity : requireActivity();
    }

    private void applyWindow(Window window) {
        if (window == null) return;
        window.setWindowAnimations(0);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        WindowManager.LayoutParams params = window.getAttributes();
        params.width = (int) (ResUtil.getScreenWidth() * getWidth());
        params.height = WindowManager.LayoutParams.WRAP_CONTENT;
        params.dimAmount = 0.35f;
        window.setAttributes(params);
    }

    @Override
    public void onItemClick(Site item) {
        if (listener != null) listener.setSite(item);
        dismiss();
    }

    @Override
    public void dismiss() {
        if (directDialog != null) directDialog.dismiss();
        else super.dismiss();
    }

    @Override
    public void onStart() {
        super.onStart();
        applyWindow(getDialog() == null ? null : getDialog().getWindow());
        if (adapter != null && adapter.getTotalCount() == 0) dismiss();
    }
}
