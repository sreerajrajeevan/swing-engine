package com.sree.swingengine.paper;

import com.sree.swingengine.entity.BaseEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import java.time.LocalDate;
import static lombok.AccessLevel.PROTECTED;

@Entity
@Table(name="paper_journal",uniqueConstraints=@UniqueConstraint(name="uk_paper_journal_version",columnNames="strategy_version"))
@Getter @NoArgsConstructor(access=PROTECTED)
public class PaperJournal extends BaseEntity {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @Enumerated(EnumType.STRING) @Column(name="strategy_version",nullable=false,updatable=false,length=40)
    private StrategyVersion strategyVersion;
    @Column(name="start_session",nullable=false,updatable=false) private LocalDate startSession;
    @Column(name="last_processed_session",nullable=false) private LocalDate lastProcessedSession;

    private PaperJournal(StrategyVersion version,LocalDate start){
        if(version==null||!version.productionEligible())throw new IllegalArgumentException("Only a production-eligible strategy may open a prospective journal");
        if(start==null)throw new IllegalArgumentException("Prospective start session required");
        strategyVersion=version;startSession=start;lastProcessedSession=start;
    }
    public static PaperJournal open(StrategyVersion version,LocalDate start){return new PaperJournal(version,start);}
    public void requireProspective(LocalDate session){
        if(session==null||session.isBefore(startSession)||session.isBefore(lastProcessedSession))
            throw new IllegalArgumentException("Paper journal cannot be backdated before its prospective watermark");
    }
    public void markProcessed(LocalDate session){requireProspective(session);if(session.isAfter(lastProcessedSession))lastProcessedSession=session;}
}
