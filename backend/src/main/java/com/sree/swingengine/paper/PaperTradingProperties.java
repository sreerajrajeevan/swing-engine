package com.sree.swingengine.paper;

import com.sree.swingengine.analysis.sizing.AccountRiskProfile;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

@Component
@ConfigurationProperties(prefix="paper.trading")
public class PaperTradingProperties {
    private boolean enabled;
    private boolean scheduleEnabled;
    private String cron="0 15 18 * * MON-FRI";
    private LocalDate enabledFromSession;
    private BigDecimal accountCapital,riskPercentPerTrade,maxPositionExposurePercent,maxPositionValue;
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;}
    public boolean isScheduleEnabled(){return scheduleEnabled;} public void setScheduleEnabled(boolean v){scheduleEnabled=v;}
    public String getCron(){return cron;} public void setCron(String v){cron=v;}
    public LocalDate getEnabledFromSession(){return enabledFromSession;} public void setEnabledFromSession(LocalDate v){enabledFromSession=v;}
    public BigDecimal getAccountCapital(){return accountCapital;} public void setAccountCapital(BigDecimal v){accountCapital=v;}
    public BigDecimal getRiskPercentPerTrade(){return riskPercentPerTrade;} public void setRiskPercentPerTrade(BigDecimal v){riskPercentPerTrade=v;}
    public BigDecimal getMaxPositionExposurePercent(){return maxPositionExposurePercent;} public void setMaxPositionExposurePercent(BigDecimal v){maxPositionExposurePercent=v;}
    public BigDecimal getMaxPositionValue(){return maxPositionValue;} public void setMaxPositionValue(BigDecimal v){maxPositionValue=v;}
    public Optional<AccountRiskProfile> accountProfile(){
        boolean any=accountCapital!=null||riskPercentPerTrade!=null||maxPositionExposurePercent!=null||maxPositionValue!=null;
        if(!any)return Optional.empty();
        if(accountCapital==null||riskPercentPerTrade==null||maxPositionExposurePercent==null)
            throw new IllegalStateException("Paper sizing requires capital, risk percent, and exposure percent together");
        return Optional.of(new AccountRiskProfile(accountCapital,riskPercentPerTrade,maxPositionExposurePercent,maxPositionValue));
    }
}
