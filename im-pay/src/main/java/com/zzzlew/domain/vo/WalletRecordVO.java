package com.zzzlew.domain.vo;

import lombok.Data;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class WalletRecordVO {
    private Long id;
    private BigDecimal amount;
    /**
     * 1充值 2提现 3打赏支出 4打赏收入 5红包支出 6红包收入
     */
    private Integer type;
    private String typeDesc;
    // 钱包流水关联的业务 ID 可能超过 JavaScript 能精确表示的整数范围。
    @JsonSerialize(using = ToStringSerializer.class)
    private Long businessId;
    private BigDecimal beforeBalance;
    private BigDecimal afterBalance;
    private String remark;
    private LocalDateTime createTime;
}
