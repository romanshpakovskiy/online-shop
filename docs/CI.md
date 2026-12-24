# CI и защита ветки `main`

## Что запускается

Workflow [`.github/workflows/check.yml`](../.github/workflows/check.yml) запускается на каждом
`pull_request` в `main` и на каждом `push` в `main`.

- Job: **`check`** (это имя используется в обязательной проверке ветки).
- Runner: `ubuntu-latest`, таймаут 30 минут, права только `contents: read`, секреты не нужны.
- Окружение: Temurin JDK 21, Node 22, pnpm 12.18.0; включён кеш Gradle (`~/.gradle`) и pnpm store
  по `web/pnpm-lock.yaml`.
- Команда: **`make check`** — та же единственная точка проверки, что и локально (`AGENTS.md`):
  `./gradlew check integrationTest` (unit-тесты, detekt, интеграционные сценарии на PostgreSQL 18 в
  Testcontainers) и `pnpm -C web install --frozen-lockfile && pnpm -C web check && pnpm -C web lint &&
  pnpm -C web test`.
- Testcontainers использует Docker, доступный на GitHub-hosted `ubuntu-latest`; отдельных шагов
  запуска Docker и дополнительных переменных окружения не требуется.
- `concurrency` отменяет предыдущий запуск по тому же PR (`cancel-in-progress: true`); push в `main`
  идёт отдельной группой.

Новый запуск по PR отменяет старый; устаревшие проверки не блокируют новую ревизию. Посмотреть
запуски: `gh run list --workflow=check.yml` или вкладка **Actions** в репозитории.

## Локальная проверка

Тот же результат, что ожидается в CI:

```bash
make check
```

Нужны JDK 21 (или JDK 17+ с toolchain 21), Docker, Node 22+ и pnpm 12.18.0. Первый запуск дольше:
скачиваются дистрибутив Gradle, зависимости и образ PostgreSQL.

## Включить защиту `main` (branch protection)

Настройки репозитория workflow не меняет — включите их один раз после первого зелёного запуска
`check`.

### Через веб-интерфейс

1. Убедитесь, что job `check` хотя бы раз успешно прошёл на PR или в `main` (иначе GitHub не предложит
   его в списке проверок).
2. **Settings → Branches → Add branch protection rule** (или **Settings → Rules → Rulesets** для
   ruleset) для ветки `main`.
3. Включите:
   - **Require a pull request before merging**; при необходимости — **Require approvals** (для
     командной работы; владелец репозитория не может одобрить собственный PR, поэтому единственному
     разработчику лучше оставить approvals выключенными или использовать второго ревьюера).
   - **Require status checks to pass before merging** → в списке проверок выберите **`check`**;
     включите **Require branches to be up to date before merging**, чтобы проверка шла на актуальном
     `main`.
   - **Require conversation resolution before merging** — по желанию.
   - Запретите **Allow force pushes** и **Allow deletions**.
4. Сохраните правило. Теперь красный `check` блокирует merge, а при `strict` — и merge устаревшей
   ветки до перезапуска проверки.

### Через `gh api`

Минимальная защита: обязательный `check`, актуальная ветка, запрет force-push и удаления.
`enforce_admins: true` применяет правила и к администраторам; если нужен обход владельцем, поставьте
`false`.

```bash
gh api --method PUT repos/romanshpakovskiy/online-shop/branches/main/protection \
  --input - <<'JSON'
{
  "required_status_checks": {
    "strict": true,
    "contexts": ["check"]
  },
  "enforce_admins": true,
  "required_pull_request_reviews": null,
  "restrictions": null,
  "required_conversation_resolution": true,
  "allow_force_pushes": false,
  "allow_deletions": false
}
JSON
```

Если нужен обязательный ревьюер (не менее одного одобрения) и сброс одобрений при новых коммитах:

```bash
gh api --method PATCH \
  repos/romanshpakovskiy/online-shop/branches/main/protection/required_pull_request_reviews \
  --input - <<'JSON'
{
  "required_approving_review_count": 1,
  "dismiss_stale_reviews": true,
  "require_last_push_approval": false
}
JSON
```

Проверить настройку и статус проверок PR:

```bash
gh api repos/romanshpakovskiy/online-shop/branches/main/protection
gh pr checks <номер-PR>
```

### Merge queue (по желанию)

Для последовательного слияния нескольких PR с перепроверкой на актуальном `main` можно включить
**Require merge queue** в ruleset. Тогда добавьте в `.github/workflows/check.yml` триггер:

```yaml
on:
  merge_group:
```

и оставьте обязательным тот же check `check`. Для текущего размера репозитория очередь не обязательна:
достаточно `strict: true` в required status checks.
