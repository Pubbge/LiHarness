import { PLANNED, type PlannedFeature } from "../features";
import { Icon } from "./Icon";

/** 还没实现的页面：说明它以后做什么、在第几章做 */
export function ComingSoon({ feature }: { feature: PlannedFeature }) {
  const p = PLANNED[feature];
  return (
    <div className="coming-soon">
      <div className="coming-soon-icon">
        <Icon name="sparkle" size={22} />
      </div>
      <h3>{p.label}</h3>
      <p>{p.desc}</p>
      <span className="pill">{p.chapter ? `第 ${p.chapter} 章实现` : "暂未排期"}</span>
    </div>
  );
}
