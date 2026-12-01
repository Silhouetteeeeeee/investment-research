package com.investmentresearch.core.service;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一次提问的调用方与断开标记。
 *
 * <p>调用方键今天是访问令牌对应的 principal 名（{@code api-token}）。账号体系落地后，只要
 * principal 名换成用户 id，同一套分桶就会按人生效，计数器不用改。
 */
public final class CallContext {
    private final String callerId;
    private final AtomicBoolean clientGone = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();

    public CallContext(String callerId) {
        this.callerId = callerId;
    }

    public static CallContext anonymous() {
        return new CallContext(null);
    }

    public String callerId() {
        return callerId;
    }

    /** @return 这次是不是第一个观察到断开的人；后来的调用直接返回 false，避免重复取消。 */
    public boolean markClientGone() {
        return clientGone.compareAndSet(false, true);
    }

    public boolean clientGone() {
        return clientGone.get();
    }

    /** 回答线程自己收尾之前设上，容器的完成回调才不会把正常结束当成断线。 */
    public void markFinished() {
        finished.set(true);
    }

    public boolean finished() {
        return finished.get();
    }
}
