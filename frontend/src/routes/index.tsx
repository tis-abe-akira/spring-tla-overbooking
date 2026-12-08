import { createFileRoute } from '@tanstack/react-router';
import { OverbookingLabPage } from '../components/OverbookingLabPage';

export const Route = createFileRoute('/')({
  component: OverbookingLabPage,
});
