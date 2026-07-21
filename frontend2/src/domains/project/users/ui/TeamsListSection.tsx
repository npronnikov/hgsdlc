/**
 * TeamsListSection — state-less блок рельсы teams (левая колонка).
 * Порт дословный render-блока `.users-team-rail` из pages/Users.jsx.
 */

import { Button, Card, Dropdown, Empty, Tag } from 'antd';
import type { MenuProps } from 'antd';
import { DeleteOutlined, EditOutlined, MoreOutlined } from '@ant-design/icons';
import { TESTIDS } from '@shared/index';
import type { AdminTeam } from '../hooks';
import type { TeamStats } from '../hooks';

interface TeamsListSectionProps {
  teams: AdminTeam[];
  loading: boolean;
  selectedTeamId: string | null;
  teamStatsById: Map<string, TeamStats>;
  onSelectTeam: (teamId: string) => void;
  onEdit: (team: AdminTeam) => void;
  onStatusChange: (team: AdminTeam, status: string) => void;
}

export function TeamsListSection({
  teams,
  loading,
  selectedTeamId,
  teamStatsById,
  onSelectTeam,
  onEdit,
  onStatusChange,
}: TeamsListSectionProps): JSX.Element {
  const teamMenuItems = (team: AdminTeam): MenuProps['items'] => {
    const items: NonNullable<MenuProps['items']> = [
      { key: 'edit', label: 'Edit', icon: <EditOutlined /> },
    ];
    items.push({
      key: team.status === 'archived' ? 'restore' : 'archive',
      label: team.status === 'archived' ? 'Restore' : 'Archive',
      icon: <DeleteOutlined />,
      danger: team.status !== 'archived',
      disabled: Boolean(team.default_team) && team.status !== 'archived',
    });
    return items;
  };

  return (
    <Card
      className="users-team-rail"
      title="Teams"
      extra={<Tag>{teams.length}</Tag>}
      loading={loading}
    >
      {teams.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="No teams found" />
      ) : (
        <div className="users-team-list">
          {teams.map((team) => {
            const stats =
              teamStatsById.get(team.id) || { users: 0, owners: 0, members: 0, projects: 0 };
            const selected = team.id === selectedTeamId;
            return (
              <div
                key={team.id}
                className={`users-team-card${selected ? ' is-selected' : ''}`}
                data-testid={TESTIDS.admin.teamCard}
                onClick={() => onSelectTeam(team.id)}
              >
                <div className="users-team-card-header">
                  <div className="users-team-card-title-wrap">
                    <div className="users-team-card-title">{team.name}</div>
                    {team.default_team ? (
                      <div className="users-team-card-subtitle">Default team</div>
                    ) : null}
                  </div>
                  <div className="users-team-card-actions" onClick={(event) => event.stopPropagation()}>
                    <Tag color={team.status === 'archived' ? 'default' : 'success'}>
                      {team.status}
                    </Tag>
                    <Dropdown
                      trigger={['click']}
                      menu={{
                        items: teamMenuItems(team),
                        onClick: ({ key }) => {
                          if (key === 'edit') {
                            onEdit(team);
                          }
                          if (key === 'archive') {
                            onStatusChange(team, 'archived');
                          }
                          if (key === 'restore') {
                            onStatusChange(team, 'active');
                          }
                        },
                      }}
                    >
                      <Button
                        type="text"
                        size="small"
                        icon={<MoreOutlined />}
                        className="resource-card-menu"
                        onClick={(event) => event.stopPropagation()}
                      />
                    </Dropdown>
                  </div>
                </div>
                <div className="users-team-card-meta">
                  <span>{stats.users} users</span>
                  <span>{stats.projects} projects</span>
                </div>
                <div className="users-team-card-meta">
                  <span>{stats.owners} owners</span>
                  <span>{stats.members} members</span>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </Card>
  );
}
