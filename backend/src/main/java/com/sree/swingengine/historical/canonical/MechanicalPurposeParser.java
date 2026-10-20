package com.sree.swingengine.historical.canonical;
import com.sree.swingengine.historical.entity.MechanicalActionComponent;
import java.math.*;
import java.util.*;
import java.util.regex.*;
public final class MechanicalPurposeParser {
 private MechanicalPurposeParser(){}
 private static final Pattern BONUS=Pattern.compile("BONUS ([0-9]+)\\s*:\\s*([0-9]+)");
 private static final Pattern SPLIT=Pattern.compile("(?:FV SPLT FRM RS |FV SPL )([0-9]+(?:\\.[0-9]+)?) TO (RS |RE )?([0-9]+(?:\\.[0-9]+)?)");
 public static List<MechanicalActionComponent> parse(String purpose){
 if(purpose==null)return List.of();var result=new ArrayList<MechanicalActionComponent>();
 for(String part:purpose.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+"," ").split("/",-1)){
 var bonus=BONUS.matcher(part.trim());var split=SPLIT.matcher(part.trim());
 BigDecimal a,b;CanonicalActionType type;
 if(bonus.matches()){a=new BigDecimal(bonus.group(1));b=new BigDecimal(bonus.group(2));type=CanonicalActionType.BONUS;}
 else if(split.matches()){if(part.trim().startsWith("FV SPLT FRM RS ")&&split.group(2)==null)return List.of();a=new BigDecimal(split.group(1));b=new BigDecimal(split.group(3));if("RE ".equals(split.group(2))&&b.compareTo(BigDecimal.ONE)!=0)return List.of();if(a.compareTo(b)==0)return List.of();type=b.compareTo(a)>0?CanonicalActionType.REVERSE_SPLIT:CanonicalActionType.SPLIT;}
 else return List.of();
 if(a.signum()<=0||b.signum()<=0||a.scale()>12||b.scale()>12||a.precision()-a.scale()>26||b.precision()-b.scale()>26)return List.of();
 result.add(new MechanicalActionComponent(type,a,b));
 }return List.copyOf(result);
 }
 public static boolean mechanical(CanonicalActionType type){return Set.of(CanonicalActionType.SPLIT,CanonicalActionType.REVERSE_SPLIT,CanonicalActionType.BONUS,CanonicalActionType.COMBINED_MECHANICAL).contains(type);}
}
