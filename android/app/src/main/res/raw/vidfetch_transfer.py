"""Run the bundled yt-dlp CLI with checkpoints for Android's download service."""
import json
import os
from pathlib import Path
import sys

engine, folder, resume, had_progress, *args = sys.argv[1:]
sys.path.insert(0, engine)
sys.argv = [engine, *args]

from yt_dlp import YoutubeDL, main
from yt_dlp.downloader import get_suitable_downloader
from yt_dlp.downloader.common import FileDownloader
from yt_dlp.downloader.fragment import FragmentFD
from yt_dlp.downloader.http import HttpFD
from yt_dlp.utils import DownloadError

folder = Path(folder)
checkpoint = folder / 'transfer.json'
has_payload = any(
    entry.is_file() and entry.stat().st_size > 0
    for entry in folder.iterdir()
    if entry.name not in ('transfer.json', 'transfer.new', 'publication.json')
)
resuming = resume == 'true' and has_payload


def restart_required(*_args):
    raise DownloadError('VIDFETCH_RESTART_REQUIRED')


def identity(info):
    streams = info.get('requested_formats') or [info]
    fields = ('format_id', 'protocol', 'ext', 'filesize', 'vcodec', 'acodec')
    return [info.get('id'), info.get('title'), [[stream.get(key) for key in fields] for stream in streams]]


process_info = YoutubeDL.process_info


def checked_info(ydl, info):
    current = identity(info)
    if resuming:
        try:
            previous = json.loads(checkpoint.read_text(encoding='utf-8'))
        except (OSError, ValueError):
            restart_required()
        if previous != current:
            restart_required()
        for stream in info.get('requested_formats') or [info]:
            downloader = get_suitable_downloader(stream, ydl.params)
            if downloader is None or not issubclass(downloader, (HttpFD, FragmentFD)):
                restart_required()
    else:
        temporary = folder / 'transfer.new'
        temporary.write_text(json.dumps(current), encoding='utf-8')
        os.replace(temporary, checkpoint)
    return process_info(ydl, info)


YoutubeDL.process_info = checked_info

write_fragment = FragmentFD._write_ytdl_file


def checkpoint_fragment(downloader, ctx):
    # yt-dlp flushes the assembled data before recording the completed fragment.
    path = Path(ctx['tmpfilename'])
    ctx.setdefault('extra_state', {})['vidfetch_bytes'] = path.stat().st_size if path.exists() else 0
    write_fragment(downloader, ctx)


FragmentFD._write_ytdl_file = checkpoint_fragment

if resuming:
    FileDownloader.report_unable_to_resume = restart_required
    open_file = FileDownloader.sanitize_open

    def checked_open(downloader, name, mode):
        path = Path(name)
        if mode.startswith('w') and name.endswith('.part') and path.is_file() and path.stat().st_size:
            restart_required()
        return open_file(downloader, name, mode)

    FileDownloader.sanitize_open = checked_open
    prepare_fragment = FragmentFD._prepare_frag_download

    def checked_fragment(downloader, ctx):
        path = Path(downloader.temp_name(ctx['filename']))
        if path.is_file() and path.stat().st_size:
            try:
                state = json.loads(Path(downloader.ytdl_filename(ctx['filename'])).read_text())['downloader']
                size = state['extra_state']['vidfetch_bytes']
                index = state['current_fragment']['index']
            except (OSError, ValueError, KeyError, TypeError):
                restart_required()
            if size != path.stat().st_size or not 0 < index <= ctx['total_frags']:
                restart_required()
        return prepare_fragment(downloader, ctx)

    FragmentFD._prepare_frag_download = checked_fragment

if (had_progress == 'true' and not has_payload) or (resuming and '--force-overwrites' in args):
    print('ERROR: VIDFETCH_RESTART_REQUIRED', file=sys.stderr)
    sys.exit(1)

main()
