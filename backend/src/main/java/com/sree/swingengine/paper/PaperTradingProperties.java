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
    private BigDecimal accountCapital,riskPercentPerTrade,maxPositionExposurePercent,maxPositionValue,maxGrossExposurePercent;
    private Integer maxConcurrentPositions;
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;}
    public boolean isScheduleEnabled(){return scheduleEnabled;} public void setScheduleEnabled(boolean v){scheduleEnabled=v;}
    public String getCron(){return cron;} public void setCron(String v){cron=v;}
    public LocalDate getEnabledFromSession(){return enabledFromSession;} public void setEnabledFromSession(LocalDate v){enabledFromSession=v;}
    public BigDecimal getAccountCapital(){return accountCapital;} public void setAccountCapital(BigDecimal v){accountCapital=v;}
    public BigDecimal getRiskPercentPerTrade(){return riskPercentPerTrade;} public void setRiskPercentPerTrade(BigDecimal v){riskPercentPerTrade=v;}
    public BigDecimal getMaxPositionExposurePercent(){return maxPositionExposurePercent;} public void setMaxPositionExposurePercent(BigDecimal v){maxPositionExposurePercent=v;}
    public BigDecimal getMaxPositionValue(){return maxPositionValue;} public void setMaxPositionValue(BigDecimal v){maxPositionValue=v;}
    public BigDecimal getMaxGrossExposurePercent(){return maxGrossExposurePercent;} public void setMaxGrossExposurePercent(BigDecimal v){maxGrossExposurePercent=v;}
    public Integer getMaxConcurrentPositions(){return maxConcurrentPositions;} public void setMaxConcurrentPositions(Integer v){maxConcurrentPositions=v;}
    public PaperPortfolioPolicy requirePortfolioPolicy(){
        if(accountCapital==null||riskPercentPerTrade==null||maxPositionExposurePercent==null||maxConcurrentPositions==null||maxGrossExposurePercent==null)
            throw new IllegalStateException("Paper portfolio sizing is not configured; capital, risk, position allocation, maximum positions, and gross exposure are all required");
        return new PaperPortfolioPolicy(accountCapital,riskPercentPerTrade,maxPositionExposurePercent,maxConcurrentPositions,maxGrossExposurePercent,maxPositionValue);
    }
    public Optional<AccountRiskProfile> accountProfile(){
        boolean any=accountCapital!=null||riskPercentPerTrade!=null||maxPositionExposurePercent!=null||maxPositionValue!=null||maxConcurrentPositions!=null||maxGrossExposurePercent!=null;
        if(!any)return Optional.empty();
        if(accountCapital==null||riskPercentPerTrade==null||maxPositionExposurePercent==null)
            throw new IllegalStateException("Paper sizing requires capital, risk percent, and exposure percent together");
        return Optional.of(new AccountRiskProfile(accountCapital,riskPercentPerTrade,maxPositionExposurePercent,maxPositionValue));
    }
}
