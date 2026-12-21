-- 첫 게임 설정. 앱 기본값(src/config/*.default.json)과 같은 값으로 시작한다
insert into game_configs (version, weapons, enemies, stages, published_at)
values (
    1,
    '[{"code": "BASIC", "name": "기본", "damage": 100, "rpm": 300, "magazineSize": 30, "reloadMs": 1500}]'::jsonb,
    '[{"code": "DUMMY", "name": "연습용 적", "hp": 100, "radiusM": 0.3}]'::jsonb,
    '[]'::jsonb,
    '2026-12-21T00:00:00Z'
);
