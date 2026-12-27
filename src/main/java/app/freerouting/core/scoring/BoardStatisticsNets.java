package app.freerouting.core.scoring;

import com.google.gson.annotations.SerializedName;
import java.io.Serializable;

/** Statistics of the nets (unrouted connections) of a board. */
public class BoardStatisticsNets implements Serializable {

  @SerializedName("total_count")
  public Integer totalCount;

  @SerializedName("class_count")
  public Integer classCount;

  @SerializedName("length_violations_count")
  public Integer lengthViolationsCount;

  @SerializedName("diff_pair_skew_violations_count")
  public Integer diffPairSkewViolationsCount;

  @SerializedName("diff_pair_coupling_violations_count")
  public Integer diffPairCouplingViolationsCount;

  @SerializedName("matched_group_violations_count")
  public Integer matchedGroupViolationsCount;
}
