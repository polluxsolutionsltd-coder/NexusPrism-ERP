import { Tabs } from '../../components/ui';
import { useRoute } from '../../hooks';
import { useSession } from '../../session';
import { Tenders } from './Tenders';
import { Projects } from './Projects';

const TABS: [string, string][] = [
  ['tenders', 'Tenders'],
  ['projects', 'Projects'],
];

/** Tenders from bidding to result, and projects from idea or award to support. */
export function ProjectsPage({ sub }: { sub?: string }) {
  const { entity } = useSession();
  const [route] = useRoute();
  const active = TABS.some(([k]) => k === sub) ? sub! : 'tenders';
  const id = route[2];
  if (!entity) return <p className="muted">No company is available.</p>;
  return (
    <>
      <Tabs tabs={TABS} active={active} onSelect={(k) => (window.location.hash = `#/projects/${k}`)} />
      {active === 'tenders' && <Tenders key={id ?? 'list'} id={id} />}
      {active === 'projects' && <Projects key={id ?? 'list'} id={id} />}
    </>
  );
}
