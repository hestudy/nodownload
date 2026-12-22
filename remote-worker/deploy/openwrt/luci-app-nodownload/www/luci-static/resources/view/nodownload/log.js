'use strict';
'require dom';
'require fs';
'require poll';
'require view';

return view.extend({
	render: function () {
		var box = E('div', {
			id: 'nodownload_log_box',
			style: 'padding:12px;background:#0f172a;color:#e2e8f0;border-radius:8px;max-height:540px;overflow:auto;font-family:monospace;font-size:12px;'
		}, '正在读取运行日志...');

		poll.add(function () {
			return fs.exec('/sbin/logread', ['-e', 'nodownload-worker']).then(function (res) {
				var lines = (res.stdout || '').trim().split('\n').filter(Boolean);
				var tail = lines.slice(-120).join('\n');
				dom.content(box, E('pre', { style: 'margin:0;white-space:pre-wrap;word-break:break-all;' }, [
					tail || '暂无 nodownload-worker 日志。'
				]));
				box.scrollTop = box.scrollHeight;
			}).catch(function (err) {
				dom.content(box, E('pre', { style: 'margin:0;color:#f87171;' }, [
					'读取日志失败: ' + String(err)
				]));
			});
		});

		return E([
			E('div', { class: 'cbi-map' }, [
				E('h2', {}, 'noDownload 运行日志'),
				E('div', { class: 'cbi-section' }, [
					box,
					E('div', { style: 'text-align:right;margin-top:8px;color:#888;font-size:12px;' },
						'自动每 ' + L.env.pollinterval + ' 秒刷新（显示最近 120 条）')
				])
			])
		]);
	},

	handleSaveApply: null,
	handleSave: null,
	handleReset: null
});
