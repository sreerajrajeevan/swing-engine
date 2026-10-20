import com.sree.swingengine.historical.adjustment.AnalyticalSplitSeries;
import com.sree.swingengine.historical.entity.CanonicalCorporateAction;
import com.sree.swingengine.historical.canonical.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.time.*;
/** Read-only bridge to the existing official analytical-factor gate. No Spring startup. */
public class OfficialShieldFactors {
 public static void main(String[] args) throws Exception {
  var p=new Properties();try(var in=Files.newInputStream(Path.of(args[0]))){p.load(in);}
  var out=new ArrayList<Map<String,String>>();
  try(var c=DriverManager.getConnection(p.getProperty("spring.datasource.url"),p.getProperty("spring.datasource.username"),p.getProperty("spring.datasource.password"))){
   c.setReadOnly(true);c.setAutoCommit(false);
   try(var s=c.createStatement();var r=s.executeQuery("SELECT * FROM historical_canonical_corporate_action ORDER BY action_id")){
    while(r.next()){
     var a=new CanonicalCorporateAction();a.setActionId(r.getObject("action_id",UUID.class));a.setSecurityId(r.getObject("security_id",UUID.class));
     a.setActionType(CanonicalActionType.valueOf(r.getString("action_type")));a.setCanonicalStatus(CanonicalStatus.valueOf(r.getString("canonical_status")));
     a.setAdjustmentEligibility(AdjustmentEligibility.valueOf(r.getString("adjustment_eligibility")));
     a.setPurposeRawRepresentative(r.getString("purpose_raw_representative"));a.setOldFaceValue(r.getBigDecimal("old_face_value"));a.setNewFaceValue(r.getBigDecimal("new_face_value"));
     a.setBonusNewShares(r.getBigDecimal("bonus_new_shares"));a.setBonusExistingShares(r.getBigDecimal("bonus_existing_shares"));
     var ex=r.getDate("ex_date");var first=r.getDate("first_observed_session");if(ex==null||first==null)continue;
     a.setExDate(ex.toLocalDate());a.setFirstObservedSession(first.toLocalDate());
     var f=AnalyticalSplitSeries.factor(a,ex.toLocalDate().isAfter(first.toLocalDate())?ex.toLocalDate():first.toLocalDate());
     if(f.isPresent()) {var v=f.get();out.add(Map.of("action_id",v.actionId().toString(),"security_id",v.securityId().toString(),"ex_date",v.exDate().toString(),"first_observed_session",v.firstObservedSession().toString(),"numerator",v.exactPriceFactor().numerator().toString(),"denominator",v.exactPriceFactor().denominator().toString()));}
    }
   }c.rollback();
  }
  Files.writeString(Path.of(args[1]),new ObjectMapper().writeValueAsString(out));System.out.println("Official engine accepted factors: "+out.size());
 }
}
