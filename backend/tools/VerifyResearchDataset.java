import com.sree.swingengine.backtest.data.FrozenResearchDataset;
import java.nio.file.*;
class VerifyResearchDataset {
 public static void main(String[] args)throws Exception {
  if(args.length!=1)throw new IllegalArgumentException("Explicit pinned manifest SHA-256 required");
  var rows=FrozenResearchDataset.loadDevelopment(Path.of("research-data/NSE-RESEARCH-2023PREFIX-V1"),args[0],Path.of("."));
  System.out.println("VERIFIED_DEVELOPMENT symbols="+rows.size()+" prices="+rows.stream().mapToLong(r->r.prices().size()).sum()+" indicators="+rows.stream().mapToLong(r->r.indicators().size()).sum());
  System.out.println("PROTECTED_DATA_NOT_LOADED_FOR_ANALYSIS=true");
 }
}
