'use strict';
'require form';
'require poll';
'require rpc';
'require uci';
'require view';

const callServiceList = rpc.declare({
	object: 'service',
	method: 'list',
	params: ['name'],
	expect: { '': {} }
});

function getServiceStatus() {
	return L.resolveDefault(callServiceList('nodownload-worker'), {}).then(function (res) {
		var isRunning = false;
		try {
			var instances = res['nodownload-worker'] && res['nodownload-worker']['instances'];
			if (instances) {
				Object.keys(instances).forEach(function (k) {
					if (instances[k] && instances[k].running) {
						isRunning = true;
					}
				});
			}
		} catch (e) {}
		return isRunning;
	});
}

function renderStatus(isRunning, port, token) {
	var statusSpan = isRunning
		? '<span style="color:#10b981;font-weight:bold;">noDownload 远端服务运行中</span>'
		: '<span style="color:#ef4444;font-weight:bold;">noDownload 远端服务未运行</span>';

	if (!isRunning) {
		return statusSpan;
	}

	var host = window.location.hostname;
	var hash = token ? ('#token=' + encodeURIComponent(token)) : '';
	var consoleUrl = 'http://' + host + ':' + port + '/' + hash;
	var apiBase = 'http://' + host + ':' + port;

	return statusSpan +
		'&#160;&#160;<a class="btn cbi-button cbi-button-apply" href="' + consoleUrl + '" target="_blank" rel="noreferrer noopener">打开 Web 控制台</a>' +
		'&#160;<span style="color:#888;font-size:12px;">App 接口地址：<code>' + apiBase + '</code></span>';
}

return view.extend({
	load: function () {
		return Promise.all([uci.load('nodownload')]);
	},

	render: function (data) {
		var m, s, o;
		var port = uci.get(data[0], 'config', 'listen_port') || '9830';
		var token = uci.get(data[0], 'config', 'token') || '';

		m = new form.Map(
			'nodownload',
			'noDownload 远端下载服务',
			'配合 Android 端 noDownload 实现「手机抓取、软路由并发下载与纯 Go 无损合流」，并支持远程 Range 串流播放与拉回本机。'
		);

		s = m.section(form.TypedSection);
		s.anonymous = true;
		s.render = function () {
			poll.add(function () {
				return L.resolveDefault(getServiceStatus()).then(function (running) {
					var el = document.getElementById('nodownload_status');
					if (el) {
						el.innerHTML = renderStatus(running, port, token);
					}
				});
			});
			return E('div', { class: 'cbi-section', id: 'status_bar' }, [
				E('p', { id: 'nodownload_status' }, '正在检测服务状态...')
			]);
		};

		s = m.section(form.NamedSection, 'config', 'nodownload', '基础配置');

		o = s.option(form.Flag, 'enabled', '启用服务');
		o.default = o.enabled;
		o.rmempty = false;

		o = s.option(form.Value, 'listen_addr', '监听地址', '默认 0.0.0.0，也可绑定 Mesh 网卡地址如 100.127.244.12。');
		o.placeholder = '0.0.0.0';
		o.default = '0.0.0.0';

		o = s.option(form.Value, 'listen_port', '监听端口');
		o.datatype = 'port';
		o.placeholder = '9830';
		o.default = '9830';

		o = s.option(form.Value, 'token', 'Bearer Token 鉴权密钥', '手机端 noDownload App 连接时需填写此密钥；点击上方「打开 Web 控制台」会自动带入登录。');
		o.password = true;
		o.rmempty = true;

		o = s.option(form.Value, 'output_dir', '视频保存目录', '成品 MP4 落盘目录（建议放在外接硬盘，可直接给 Samba 共享）。');
		o.placeholder = '/tmp/mountd/disk1_part1/noDownload';
		o.default = '/tmp/mountd/disk1_part1/noDownload';

		o = s.option(form.Value, 'work_dir', '临时分片目录', '存放下载中的临时分片与任务索引，建议与保存目录在同一外接盘上。');
		o.placeholder = '/tmp/mountd/disk1_part1/.nodownload_work';
		o.default = '/tmp/mountd/disk1_part1/.nodownload_work';

		o = s.option(form.Value, 'require_mount', '外接盘挂载校验路径', '留空则不校验；填写后若外接硬盘断开，将拒绝写入以防撑爆内部闪存。');
		o.placeholder = '/tmp/mountd/disk1_part1';
		o.default = '/tmp/mountd/disk1_part1';

		o = s.option(form.Value, 'm3u8_concurrency', 'M3U8 并发分片数');
		o.datatype = 'range(1,16)';
		o.default = '6';

		o = s.option(form.Value, 'mp4_threads', 'MP4 Range 线程数');
		o.datatype = 'range(1,8)';
		o.default = '4';

		o = s.option(form.Value, 'max_tasks', '最大并行任务数');
		o.datatype = 'range(1,6)';
		o.default = '2';

		o = s.option(form.Value, 'mem_limit_mb', '内存软上限 (MiB)', '512 MB 内存软路由建议保持 64 MiB。');
		o.datatype = 'range(32,512)';
		o.default = '64';

		o = s.option(form.Value, 'bin_path', '可执行文件路径');
		o.placeholder = '/tmp/mountd/disk1_part1/.nodownload_bin/nodownload-worker';
		o.default = '/tmp/mountd/disk1_part1/.nodownload_bin/nodownload-worker';

		return m.render();
	}
});
