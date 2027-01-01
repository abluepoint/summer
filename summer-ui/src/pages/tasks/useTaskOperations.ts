import { useInterfaceOperations } from '@/auth/useInterfaceOperations';

const actions = ['create', 'update', 'pause', 'resume', 'trigger', 'history', 'types', 'events'] as const;
type Action = typeof actions[number];

export function useTaskOperations() {
  const { actions: hints, pending } = useInterfaceOperations(
    { kind: 'PLATFORM' }, actions.map(key => 'tasks.' + key)
  );
  return { pending, can: (action: Action) => hints['tasks.' + action] === true };
}
