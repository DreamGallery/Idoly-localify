"""Real local Git transactions for daily frozen publication; no network access."""
import csv
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import frozen_release as frozen
import release_translations as release
from export_translation_sources import safe_git_diagnostic


class FrozenBatchTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(); self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.remote, self.main, self.collab = [self.root / x for x in ('origin.git', 'main', 'collaboration')]
        self.git('init', '--bare', str(self.remote))
        self.git('init', '-b', 'main', str(self.main))
        self.identity(self.main)
        self.write(self.main, 'notice/zh-Hans.json', '{}\n')
        self.write(self.main, 'scripts/story_migration.py', '# trusted code\n')
        self.commit(self.main)
        self.git('remote', 'add', 'origin', str(self.remote), cwd=self.main)
        self.git('push', 'origin', 'main', cwd=self.main)
        self.git('clone', '-b', 'main', str(self.remote), str(self.collab)); self.identity(self.collab)
        self.git('checkout', '-b', 'collaboration', cwd=self.collab)
        self.base = self.git('rev-parse', 'HEAD', cwd=self.main)
        self.stage = self.root / 'stage'
    def git(self, *args, cwd=None):
        return subprocess.run(['git', *args], cwd=cwd, text=True, capture_output=True, check=True).stdout.strip()
    def identity(self, root, name='Fixture', email='fixture@example.invalid'):
        self.git('config', 'user.name', name, cwd=root)
        self.git('config', 'user.email', email, cwd=root)
    def write(self, root, path, value):
        target = root / path; target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(value); return target
    def commit(self, root):
        self.git('add', '.', cwd=root); self.git('commit', '-m', 'Fixture', cwd=root)
        return self.git('rev-parse', 'HEAD', cwd=root)
    def story(self, text='完成翻译', state='完成'):
        relative = 'story/human/main/adv_main_01.csv'
        stream = io.StringIO(); writer = csv.writer(stream, lineterminator='\n')
        writer.writerows([['id','name','text','trans'], ['1:text:0','','原文',text],
                          ['info','adv_main_01.txt','a' * 64,''], ['译者','','','']])
        self.write(self.collab, relative, stream.getvalue())
        record = {'schema_version': 1, 'file_id': 'adv_main_01',
                  'translation': {'state': state, 'revision': 1, 'operator_github': 'private-worker'},
                  'artifacts': {'translation_csv': {'path': relative}, 'translation_draft': {'path': 'draft'}},
                  'activity': ['private work history']}
        self.write(self.collab, 'records/adv_main_01.json', json.dumps(record))
        return relative
    def prepare(self):
        cutoff = self.commit(self.collab)
        hashes = frozen.stage_cutoff(self.main, self.collab, self.stage)
        return {'schema_version': 1, 'cutoff': cutoff, 'main_parent': self.base,
                'collaboration_baseline': hashes, 'text_version': 'a' * 16,
                'published_data': {}, 'assets': {}, 'plugin_version': '0.2.3', 'plugin_asset': None}
    def advance_main(self):
        self.git('fetch', 'origin', 'main', cwd=self.main)
        self.git('checkout', '--detach', 'FETCH_HEAD', cwd=self.main)
        self.base = self.git('rev-parse', 'HEAD', cwd=self.main)
    def upstream_baseline(self):
        upstream = {'schema_version': 1, 'story': {'resource_revision': 1076, 'resource_snapshot_sha256': 'a' * 64},
                    'master': {'master_tag_version': 'old', 'orig_snapshot_sha256': 'b' * 64}}
        self.write(self.main, 'upstream.json', json.dumps(upstream))
        self.base = self.commit(self.main)
        self.git('push', 'origin', 'main', cwd=self.main)
        self.git('fetch', 'origin', 'main', cwd=self.collab)
        self.git('merge', '--ff-only', 'FETCH_HEAD', cwd=self.collab)
        self.story(); receipt = self.prepare()
        upstream['master'] = {'master_tag_version': 'refreshed', 'orig_snapshot_sha256': 'c' * 64}
        self.write(self.stage, 'upstream.json', json.dumps(upstream))
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        return upstream, receipt
    def test_frozen_merge_preserves_history_but_excludes_later_collaboration(self):
        relative = self.story()
        self.write(self.collab, 'story/drafts/translation/adv_draft.csv', 'unfinished draft')
        self.write(self.collab, 'scripts/story_migration.py', 'raise RuntimeError("untrusted")')
        receipt = self.prepare()
        self.assertEqual((self.stage / 'scripts/story_migration.py').read_text(), '# trusted code\n')
        self.story('截止之后的新编辑'); newer = self.commit(self.collab)
        self.git('push', 'origin', 'collaboration', cwd=self.collab)
        commit, paths = frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-list', '--parents', '-1', commit),
                         ' '.join((commit, self.base, receipt['cutoff'])))
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-list', '--first-parent', '--count', self.base + '..main'), '1')
        history = self.git('--git-dir', str(self.remote), 'rev-list', 'main').splitlines()
        self.assertIn(receipt['cutoff'], history)
        self.assertNotIn(newer, history)
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-parse', 'collaboration'), newer)
        content = self.git('--git-dir', str(self.remote), 'show', 'main:' + relative)
        self.assertIn('完成翻译', content); self.assertNotIn('截止之后', content)
        self.assertFalse(any('drafts' in p or p.startswith('scripts/') for p in paths))
        self.assertNotIn('story/drafts/', self.git('--git-dir', str(self.remote), 'ls-tree', '-r', '--name-only', 'main'))
        self.assertEqual(self.git('--git-dir', str(self.remote), 'show', 'main:scripts/story_migration.py'), '# trusted code')
        published = self.git('--git-dir', str(self.remote), 'show', 'main:records/adv_main_01.json')
        self.assertNotIn('private', published); self.assertNotIn('draft', published)
        stored = json.loads(self.git('--git-dir', str(self.remote), 'show', 'main:' + frozen.RECEIPT))
        self.assertEqual(stored['cutoff'], receipt['cutoff'])
        self.assertEqual(self.git('status', '--porcelain', cwd=self.main), '')
    def test_consecutive_merges_retain_original_authors_dates_and_commits(self):
        initial = self.base
        for day, name in ((1, 'Translator'), (2, 'Proofreader')):
            self.identity(self.collab, name, name.lower() + '@example.invalid')
            self.story('完成翻译 ' + str(day))
            date = f'2026-10-{day:02d}T12:00:00+08:00'
            with patch.dict(os.environ, {'GIT_AUTHOR_DATE': date, 'GIT_COMMITTER_DATE': date}):
                receipt = self.prepare()
            cutoff = receipt['cutoff']
            original = self.git('cat-file', 'commit', cutoff, cwd=self.collab)
            parent = self.base
            commit, _ = frozen.commit_batch(self.main, self.stage, parent, receipt)
            self.advance_main()
            self.assertEqual(self.git('rev-list', '--parents', '-1', 'HEAD', cwd=self.main),
                             ' '.join((commit, parent, cutoff)))
            self.assertEqual(self.git('cat-file', 'commit', cutoff, cwd=self.main), original)
            self.assertEqual(self.git('rev-list', '--first-parent', '--count', initial + '..HEAD', cwd=self.main), str(day))
            self.assertEqual(frozen.receipt_commit(self.main), commit)
        self.assertEqual(set(self.git('log', '--no-merges', '--format=%an <%ae>', initial + '..HEAD', cwd=self.main).splitlines()),
                         {'Translator <translator@example.invalid>', 'Proofreader <proofreader@example.invalid>'})
    def test_movie_edits_reach_the_frozen_tree_without_drafts(self):
        path = 'movie/tall-in/mov_adv_intro.json'
        self.write(self.collab, path, '[]')
        self.write(self.collab, 'movie/notes/mov_adv_intro.json', '[]')
        self.write(self.collab, 'movie/wide/draft.json', '[]')
        receipt = self.prepare()
        self.assertIn(path, receipt['collaboration_baseline'])
        self.assertEqual(list((self.stage / 'movie').rglob('*.json')), [self.stage / path])

    def test_first_merge_after_legacy_single_parent_publication(self):
        relative = self.story()
        legacy = self.prepare()
        data = frozen.data_tree(self.stage)
        frozen.write_tree(self.main, data)
        legacy['published_data'] = {p: frozen.hashed(v) for p, v in data.items()}
        self.write(self.main, frozen.RECEIPT, json.dumps(legacy))
        self.base = self.commit(self.main)
        self.git('push', 'origin', 'main', cwd=self.main)
        legacy_commit = self.base
        self.assertEqual(frozen.receipt_commit(self.main), legacy_commit)
        self.assertNotIn(legacy['cutoff'], self.git('rev-list', 'HEAD', cwd=self.main).splitlines())
        self.story('后续正式稿')
        receipt = self.prepare()
        commit, _ = frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.advance_main()
        self.assertEqual(self.git('rev-list', '--parents', '-1', 'HEAD', cwd=self.main),
                         ' '.join((commit, legacy_commit, receipt['cutoff'])))
        self.assertIn(legacy['cutoff'], self.git('rev-list', 'HEAD', cwd=self.main).splitlines())
        self.assertIn('后续正式稿', (self.main / relative).read_text())
        self.assertEqual(frozen.receipt_commit(self.main), commit)
    def test_machine_baseline_not_overwritten_by_unchanged_old_collaboration(self):
        self.story(); receipt = self.prepare()
        self.write(self.stage, 'notice/zh-Hans.json', '{"new":"machine"}\n')
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        self.story('新人工译文'); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertEqual((self.stage / 'notice/zh-Hans.json').read_text(), '{"new":"machine"}\n')
    def test_new_incomplete_artifact_excluded_and_existing_formal_preserved_during_edit(self):
        relative = self.story(state='进行中'); receipt = self.prepare()
        self.assertFalse((self.stage / relative).exists())
        self.story(); self.commit(self.collab)
        receipt['collaboration_baseline'] = frozen.stage_cutoff(self.main, self.collab, self.stage)
        receipt['cutoff'] = self.git('rev-parse', 'HEAD', cwd=self.collab)
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        self.story('尚未完成的编辑', '进行中'); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertIn('完成翻译', (self.stage / relative).read_text())
        self.assertNotIn('尚未完成', (self.stage / relative).read_text())
    def test_intentional_withdrawal_deletes_published_layer(self):
        relative = self.story(); receipt = self.prepare()
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        (self.collab / relative).unlink(); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertFalse((self.stage / relative).exists())
        self.assertFalse((self.stage / 'records/adv_main_01.json').exists())
    def test_main_user_conflict_aborts_without_overwriting(self):
        self.story(); receipt = self.prepare()
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        self.write(self.main, 'notice/zh-Hans.json', '{"user":"main correction"}')
        self.commit(self.main)
        self.write(self.collab, 'notice/zh-Hans.json', '{"machine":"different"}'); self.commit(self.collab)
        with self.assertRaisesRegex(ValueError, 'both changed'):
            frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertIn('main correction', (self.main / 'notice/zh-Hans.json').read_text())
    def test_upstream_story_refresh_preserves_main_master_migration(self):
        main, receipt = self.upstream_baseline()
        main['master']['orig_snapshot_sha256'] = 'd' * 64
        self.write(self.main, 'upstream.json', json.dumps(main, sort_keys=True, indent=2)); self.commit(self.main)
        collab = json.loads((self.collab / 'upstream.json').read_text())
        collab['story']['resource_revision'] = 1078
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        hashes = frozen.stage_cutoff(self.main, self.collab, self.stage)
        merged = json.loads((self.stage / 'upstream.json').read_text())
        self.assertEqual(merged['story'], collab['story'])
        self.assertEqual(merged['master'], main['master'])
        self.assertEqual(hashes['upstream.json'], frozen.hashed((self.collab / 'upstream.json').read_bytes()))
        self.assertEqual(json.loads((self.main / 'upstream.json').read_text()), main)
        self.assertEqual(json.loads((self.collab / 'upstream.json').read_text()), collab)
        expected_head = self.git('rev-parse', 'HEAD', cwd=self.main)
        self.git('push', 'origin', 'HEAD:main', cwd=self.main)
        receipt.update(main_parent=expected_head, collaboration_baseline=hashes,
                       cutoff=self.git('rev-parse', 'HEAD', cwd=self.collab))
        frozen.commit_batch(self.main, self.stage, expected_head, receipt); self.advance_main()
        collab['story']['resource_revision'] = 1079
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        merged = json.loads((self.stage / 'upstream.json').read_text())
        self.assertEqual(merged['story'], collab['story'])
        self.assertEqual(merged['master'], main['master'])
    def test_upstream_unchanged_published_master_is_not_reverted_to_collaboration(self):
        main, receipt = self.upstream_baseline()
        collab = json.loads((self.collab / 'upstream.json').read_text())
        collab['story']['resource_revision'] = 1078
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        merged = json.loads((self.stage / 'upstream.json').read_text())
        self.assertEqual(merged['master'], main['master'])
        self.assertEqual(merged['story']['resource_revision'], 1078)
    def test_upstream_same_snapshot_group_conflict_still_stops(self):
        main, receipt = self.upstream_baseline()
        main['story']['resource_snapshot_sha256'] = 'd' * 64
        self.write(self.main, 'upstream.json', json.dumps(main)); self.commit(self.main)
        collab = json.loads((self.collab / 'upstream.json').read_text())
        collab['story']['resource_revision'] = 1078
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        with self.assertRaisesRegex(ValueError, 'both changed.*upstream.json/story'):
            frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertEqual(json.loads((self.main / 'upstream.json').read_text()), main)
    def test_upstream_formatting_change_does_not_revert_published_master(self):
        main, receipt = self.upstream_baseline()
        collab = json.loads((self.collab / 'upstream.json').read_text())
        self.write(self.collab, 'upstream.json', json.dumps(collab, indent=2, sort_keys=True)); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertEqual((self.stage / 'upstream.json').read_bytes(), (self.main / 'upstream.json').read_bytes())
    def test_upstream_baseline_must_match_receipt(self):
        main, receipt = self.upstream_baseline()
        stored = json.loads((self.main / frozen.RECEIPT).read_text())
        stored['published_data']['upstream.json'] = 'f' * 64
        self.write(self.main, frozen.RECEIPT, json.dumps(stored)); self.commit(self.main)
        collab = json.loads((self.collab / 'upstream.json').read_text())
        collab['story']['resource_revision'] = 1078
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        with self.assertRaisesRegex(ValueError, 'baseline does not match publication receipt'):
            frozen.stage_cutoff(self.main, self.collab, self.stage)
    def test_upstream_independent_changes_before_first_publication(self):
        upstream = {'schema_version': 1, 'story': {'resource_revision': 1076},
                    'master': {'master_tag_version': 'old'}}
        self.write(self.main, 'upstream.json', json.dumps(upstream)); self.commit(self.main)
        self.git('fetch', str(self.main), 'main', cwd=self.collab)
        self.git('merge', '--ff-only', 'FETCH_HEAD', cwd=self.collab)
        upstream['master']['master_tag_version'] = 'new'
        self.write(self.main, 'upstream.json', json.dumps(upstream)); self.commit(self.main)
        collab = json.loads((self.collab / 'upstream.json').read_text())
        collab['story']['resource_revision'] = 1078
        self.write(self.collab, 'upstream.json', json.dumps(collab)); self.commit(self.collab)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        merged = json.loads((self.stage / 'upstream.json').read_text())
        self.assertEqual(merged['story'], collab['story'])
        self.assertEqual(merged['master'], upstream['master'])
    def test_main_advance_after_freeze_fails_without_second_commit(self):
        self.story(); receipt = self.prepare()
        self.write(self.collab, 'README.md', 'unrelated main update'); advance = self.commit(self.collab)
        self.git('push', 'origin', 'HEAD:main', cwd=self.collab)
        with self.assertRaisesRegex(ValueError, 'Main advanced'):
            frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-parse', 'main'), advance)
    def test_failed_asset_publication_resumes_same_receipt_without_new_commit(self):
        self.story(); receipt = self.prepare()
        output = self.root / 'output'; output.mkdir()
        self.write(output, 'manifest.json', '{"version":"' + 'a' * 16 + '"}')
        self.write(output, 'text-update.zip', 'immutable archive')
        receipt['assets'] = frozen.cache_assets(self.root, receipt['text_version'], output)
        commit, _ = frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        self.story('later collaboration'); self.commit(self.collab)
        with patch.object(release, 'release_exists', return_value=None), patch.object(release, 'publish_built_assets', side_effect=RuntimeError('upload failed')):
            with self.assertRaisesRegex(RuntimeError, 'upload failed'):
                release.resume_frozen_publication('owner/repo', self.main, self.root)
        with patch.object(release, 'release_exists', return_value=None), patch.object(release, 'publish_built_assets', return_value=[]) as publish, patch('builtins.print'):
            self.assertTrue(release.resume_frozen_publication('owner/repo', self.main, self.root))
        self.assertEqual(publish.call_args.kwargs['target_commit'], commit)
        self.assertEqual(publish.call_args.args[5], receipt['text_version'])
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-list', '--first-parent', '--count', receipt['main_parent'] + '..main'), '1')
        cached = frozen.cached_assets(self.root, receipt)
        (cached / 'text-update.zip').write_text('tampered')
        with self.assertRaisesRegex(ValueError, 'missing or changed'): frozen.cached_assets(self.root, receipt)
    def test_complete_receipt_repairs_latest_without_cached_assets_or_old_plugin_republication(self):
        self.story(); receipt = self.prepare()
        receipt['assets'] = {'manifest.json': 'b' * 64, 'text-update.zip': 'c' * 64}
        commit, _ = frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        text = {'id': 31, 'tag_name': 'text-' + receipt['text_version'],
                'assets': [{'name': name, 'digest': 'sha256:' + digest}
                           for name, digest in receipt['assets'].items()]}
        with patch.object(release, 'release_exists', return_value=text), \
                patch('release_followup.GitHub') as github, \
                patch('release_latest.mark_latest') as mark, \
                patch.object(release, 'publish_built_assets') as publish, \
                patch.object(frozen, 'cached_assets') as cache:
            github.return_value.request.return_value = {'sha': commit}
            self.assertFalse(release.resume_frozen_publication('owner/repo', self.main, self.root))
            mark.assert_called_once_with(github.return_value, text)
            publish.assert_not_called(); cache.assert_not_called()
            github.return_value.request.return_value = {'sha': 'd' * 40}
            mark.reset_mock()
            with self.assertRaisesRegex(ValueError, 'receipt commit'):
                release.resume_frozen_publication('owner/repo', self.main, self.root)
            mark.assert_not_called()

    def test_initial_rollout_retires_main_drafts_only_after_collaboration_preserves_them(self):
        draft = 'story/drafts/translation/main/adv_work.csv'
        self.write(self.main, draft, 'old unpublished draft')
        self.base = self.commit(self.main)
        self.git('push', 'origin', 'main', cwd=self.main)
        self.story(); self.commit(self.collab)
        with self.assertRaisesRegex(ValueError, 'Preserve historical main work'):
            frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.write(self.collab, draft, 'old unpublished draft'); self.commit(self.collab)
        self.write(self.collab, draft, 'new unpublished draft'); cutoff = self.commit(self.collab)
        hashes = frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertFalse((self.stage / draft).exists())
        receipt = {'schema_version': 1, 'cutoff': cutoff, 'main_parent': self.base,
                   'collaboration_baseline': hashes, 'text_version': 'a' * 16}
        _, paths = frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.assertIn(draft, paths)
        self.assertEqual((self.collab / draft).read_text(), 'new unpublished draft')
        listed = self.git('--git-dir', str(self.remote), 'ls-tree', '-r', '--name-only', 'main')
        self.assertNotIn(draft, listed)

    def test_removed_json_does_not_leak_from_previous_private_checkout(self):
        from export_translation_sources import JSON_PATHS
        source, project = self.root / 'data', self.root / 'project'
        for directory in JSON_PATHS:
            self.write(source, directory + '/new.json', '{}')
            self.write(project, 'translations/' + directory + '/removed.json', '{"old":true}')
        release.replace_release_data(source, project)
        for directory in JSON_PATHS:
            self.assertFalse((project / 'translations' / directory / 'removed.json').exists())
            self.assertTrue((project / 'translations' / directory / 'new.json').is_file())

    def test_unchanged_data_and_content_do_not_need_a_new_batch(self):
        self.story(); receipt = self.prepare(); receipt['content_version'] = 'b' * 16
        frozen.commit_batch(self.main, self.stage, self.base, receipt); self.advance_main()
        self.write(self.main, 'README.md', 'only documentation changed'); self.commit(self.main)
        frozen.stage_cutoff(self.main, self.collab, self.stage)
        self.assertTrue(frozen.unchanged_batch(self.main, self.stage, 'b' * 16))
        self.assertFalse(frozen.unchanged_batch(self.main, self.stage, 'c' * 16))

    def test_migration_confirmation_must_match_formal_source_hash(self):
        relative = self.story()
        path = self.collab / 'records/adv_main_01.json'
        record = json.loads(path.read_text())
        record['source_change'] = {'status': 'confirmed', 'source_sha256': 'a' * 64}
        record['source_confirmation'] = {'source_sha256': 'b' * 64, 'confirmed_by': 'editor'}
        path.write_text(json.dumps(record))
        with self.assertRaisesRegex(ValueError, 'Invalid source confirmation'):
            frozen.projection(self.collab)
        record['source_confirmation']['source_sha256'] = 'a' * 64
        path.write_text(json.dumps(record))
        self.assertIn(relative, frozen.projection(self.collab)[0])
        record['source_change']['status'] = 'needs-confirmation'; path.write_text(json.dumps(record))
        self.assertNotIn(relative, frozen.projection(self.collab)[0])

    def test_rejected_push_reports_remote_reason_without_publishing(self):
        self.story()
        receipt = self.prepare()
        hook = self.remote / 'hooks/pre-receive'
        hook.write_text('#!/bin/sh\necho "fixture publication rejected" >&2\nexit 1\n')
        hook.chmod(0o755)
        with self.assertRaises(subprocess.CalledProcessError) as raised:
            frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.assertIn('fixture publication rejected', str(raised.exception))
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-parse', 'main'), self.base)

    def test_lost_push_response_recovers_the_same_merge_commit(self):
        self.story(); receipt = self.prepare()
        run = frozen.repository_git
        def lost_response(repository, *args):
            result = run(repository, *args)
            if args[0] == 'push':
                raise subprocess.CalledProcessError(1, ['git', 'push'], stderr='response lost')
            return result
        with patch.object(frozen, 'repository_git', side_effect=lost_response):
            commit, _ = frozen.commit_batch(self.main, self.stage, self.base, receipt)
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-parse', 'main'), commit)
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-list', '--first-parent', '--count', self.base + '..main'), '1')
        self.assertEqual(self.git('--git-dir', str(self.remote), 'rev-parse', 'main^2'), receipt['cutoff'])

    def test_git_diagnostics_redact_credentials_before_truncation(self):
        with patch.dict(os.environ, {'GH_TOKEN': 'test-private-token'}):
            result = safe_git_diagnostic('test-private-token https://user:password@github.com/repo '
                                         'ghp_fakeCredential github_pat_fakeCredential denied')
        for value in ('test-private-token', 'password', 'ghp_fakeCredential', 'github_pat_fakeCredential'):
            self.assertNotIn(value, result)
        self.assertIn('denied', result)

    def test_text_release_creation_binds_exact_main_commit_and_rejects_wrong_tag(self):
        asset = self.write(self.root, 'text-update.zip', 'archive')
        with patch('release_followup.GitHub.request', return_value=None), patch.object(release, 'release_exists', return_value=None), patch.object(release, 'run') as command:
            release.publish('owner/repo', 'text-' + 'a' * 16, [asset], False, False, target_commit=self.base)
        create = command.call_args_list[0].args[0]
        self.assertEqual(create[create.index('--target') + 1], self.base)
        with patch('release_followup.GitHub.request', return_value={'sha': 'f' * 40}), patch.object(release, 'run') as command:
            with self.assertRaisesRegex(ValueError, 'different source commit'):
                release.publish('owner/repo', 'text-' + 'a' * 16, [asset], False, False, target_commit=self.base)
            command.assert_not_called()

if __name__ == '__main__': unittest.main()
