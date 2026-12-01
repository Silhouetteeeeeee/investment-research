package com.investmentresearch.core.port;

import com.investmentresearch.core.auth.ActingUser;
import java.util.List;

/** 后台任务要按用户逐个跑时用；页面请求不走这里。 */
public interface UserDirectory {
    List<ActingUser.Principal> list();
}
