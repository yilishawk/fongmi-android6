package com.fongmi.android.tv.ui.adapter;

import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.databinding.AdapterSiteBinding;
import com.fongmi.android.tv.databinding.AdapterSiteSwitchBinding;
import com.fongmi.android.tv.setting.Setting;
import com.fongmi.android.tv.utils.Notify;

import java.util.ArrayList;
import java.util.List;

public class SiteAdapter extends RecyclerView.Adapter<SiteAdapter.ViewHolder> {

    // 照 webhtv：切换模式（type=0）用无 checkbox 的轻 item，action 模式才用带
    // MaterialCheckBox 的 item。每行 inflate 一个 MaterialCheckBox（哪怕 GONE）
    // 是列表填充段最重的部分；监听器也只在 ViewHolder 构造时设一次，不在 bind
    // 时反复分配 lambda。
    private static final int TYPE_SWITCH = 0;
    private static final int TYPE_ACTION = 1;

    private final OnClickListener listener;
    private final boolean action;
    private final List<Site> mItems;
    private int type;
    private int siteMode = Setting.getSiteMode();
    private int displayLimit = Integer.MAX_VALUE;
    // 首帧填充计时（-10 日志：view configured 97ms -> list preDraw 3104ms，
    // ~3s 全在 traversal inflate/bind）；计数供 SiteDialog 日志定量验证。
    private int createCount;
    private long createMs;
    private int bindCount;
    private long bindMs;

    public SiteAdapter(OnClickListener listener, boolean action) {
        this.listener = listener;
        this.action = action;
        this.mItems = new ArrayList<>();
        this.addAll();
    }

    public interface OnClickListener {

        void onItemClick(Site item);
    }

    public void setType(int type) {
        int oldViewType = getViewType();
        this.type = type;
        if (oldViewType != getViewType()) notifyDataSetChanged();
        else notifyItemRangeChanged(0, getItemCount());
    }

    private int getViewType() {
        return type == 0 ? TYPE_SWITCH : TYPE_ACTION;
    }

    public void selectAll() {
        setEnable(true);
    }

    public void cancelAll() {
        setEnable(false);
    }

    private void addAll() {
        // 设置弹窗（action）要能恢复显示，必须列出手动隐藏的站点；普通切换列表不显示隐藏站点。
        for (Site site : VodConfig.get().getSites()) if (!site.isHide() && (action || !site.isUserHidden())) mItems.add(site);
    }

    public List<Site> getItems() {
        return mItems;
    }

    public int getTotalCount() {
        return mItems.size();
    }

    // 首帧只 bind 一批（借鉴 webhtv INITIAL_BATCH），下一帧 showAll 展开。
    public void setDisplayLimit(int displayLimit) {
        this.displayLimit = Math.max(1, displayLimit);
    }

    public void showAll() {
        int before = getItemCount();
        displayLimit = Integer.MAX_VALUE;
        int after = getItemCount();
        if (after > before) notifyItemRangeInserted(before, after - before);
    }

    public void refreshSiteMode() {
        siteMode = Setting.getSiteMode();
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return Math.min(mItems.size(), displayLimit);
    }

    @Override
    public int getItemViewType(int position) {
        return getViewType();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        long start = System.currentTimeMillis();
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        ViewHolder holder = viewType == TYPE_ACTION ? new ViewHolder(AdapterSiteBinding.inflate(inflater, parent, false)) : new ViewHolder(AdapterSiteSwitchBinding.inflate(inflater, parent, false));
        createCount++;
        createMs += System.currentTimeMillis() - start;
        return holder;
    }

    public String getFillStats() {
        return "create=" + createCount + "/" + createMs + "ms bind=" + bindCount + "/" + bindMs + "ms";
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        long start = System.currentTimeMillis();
        // 共享 RecycledViewPool 跨次打开复用 holder：点击必须走当前 adapter，
        // 否则会落到上一次已关闭的 SiteDialog 实例上（崩溃根因）。
        holder.adapter = this;
        holder.bind(mItems.get(position));
        bindCount++;
        bindMs += System.currentTimeMillis() - start;
    }

    private boolean getChecked(Site item) {
        // 用原始值判断：隐藏站点 isSearchable/isChangeable 恒为 false，勾选态不能跟着变。
        if (type == 1) return item.getSearchable() == 1;
        if (type == 2) return item.getChangeable() == 1;
        if (type == 3) return !item.isUserHidden();
        return false;
    }

    private void setListener(Site item, int position) {
        if (type == 0) listener.onItemClick(item);
        if (type == 1) item.setSearchable(item.getSearchable() != 1).save();
        if (type == 2) item.setChangeable(item.getChangeable() != 1).save();
        if (type == 3) toggleHidden(item);
        if (type != 0) notifyItemChanged(position);
    }

    private boolean setLongListener(Site item) {
        if (type == 1) setEnable(item.getSearchable() != 1);
        if (type == 2) setEnable(item.getChangeable() != 1);
        if (type == 3) setEnable(item.isUserHidden());
        return true;
    }

    private void toggleHidden(Site item) {
        if (!item.isUserHidden() && item.equals(VodConfig.get().getHome())) {
            Notify.show("当前首页站点不能隐藏，请先切换站点");
            return;
        }
        item.setUserHidden(!item.isUserHidden());
    }

    private void setEnable(boolean enable) {
        if (type == 1) for (Site site : mItems) site.setSearchable(enable).save();
        if (type == 2) for (Site site : mItems) site.setChangeable(enable).save();
        // enable=显示；批量隐藏时跳过当前首页站点。
        if (type == 3) for (Site site : mItems) if (enable || !site.equals(VodConfig.get().getHome())) site.setUserHidden(!enable);
        notifyItemRangeChanged(0, getItemCount());
    }

    public class ViewHolder extends RecyclerView.ViewHolder {

        private final AdapterSiteBinding actionBinding;
        private final AdapterSiteSwitchBinding switchBinding;
        private Site item;
        private SiteAdapter adapter;

        ViewHolder(@NonNull AdapterSiteBinding binding) {
            super(binding.getRoot());
            this.actionBinding = binding;
            this.switchBinding = null;
            init();
        }

        ViewHolder(@NonNull AdapterSiteSwitchBinding binding) {
            super(binding.getRoot());
            this.actionBinding = null;
            this.switchBinding = binding;
            init();
        }

        private void init() {
            itemView.setOnClickListener(v -> {
                int position = getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION && item != null && adapter != null) adapter.setListener(item, position);
            });
            itemView.setOnLongClickListener(v -> item != null && adapter != null && adapter.setLongListener(item));
        }

        void bind(Site item) {
            this.item = item;
            if (actionBinding != null) {
                actionBinding.text.setText(item.getName());
                actionBinding.check.setChecked(getChecked(item));
                actionBinding.text.setSelected(item.isSelected());
                actionBinding.text.setGravity(siteMode == 0 ? Gravity.CENTER : Gravity.START);
            } else {
                switchBinding.text.setText(item.getName());
                switchBinding.text.setSelected(item.isSelected());
                switchBinding.text.setGravity(siteMode == 0 ? Gravity.CENTER : Gravity.START);
            }
        }
    }
}
