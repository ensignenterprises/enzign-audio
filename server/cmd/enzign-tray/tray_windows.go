package main

import (
	"context"
	_ "embed"
	"errors"
	"fmt"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"

	"fyne.io/systray"
	"golang.org/x/sys/windows"
)

//go:embed icon.ico
var icon []byte

// The names belong to this sign-in session, so two people can each run one.
const (
	runningName = `Local\EnzignArchiveServerRunning`
	quitName    = `Local\EnzignArchiveServerQuit`
	quitTimeout = 40 * time.Second
	openTimeout = time.Minute
)

func main() {
	if err := start(os.Args[1:]); err != nil {
		text, _ := windows.UTF16PtrFromString(err.Error())
		caption, _ := windows.UTF16PtrFromString(title)
		_, _ = windows.MessageBox(0, text, caption, windows.MB_OK|windows.MB_ICONERROR)
		os.Exit(1)
	}
}

func start(args []string) error {
	var background, quit bool
	for _, arg := range args {
		switch arg {
		case "-background":
			background = true
		case "-quit":
			quit = true
		default:
			return fmt.Errorf("unknown option %q", arg)
		}
	}
	l, err := findLayout()
	if err != nil {
		return err
	}
	quitEvent, err := namedEvent(quitName)
	if err != nil {
		return err
	}
	first, release, err := claim()
	if err != nil {
		return err
	}
	switch {
	case quit && first:
		release()
		return nil
	case quit:
		return stopOther(quitEvent)
	case !first && background:
		return nil
	case !first:
		return openPage(context.Background(), l)
	}
	defer release()
	// Left over from asking one that had ended already.
	if err := windows.ResetEvent(quitEvent); err != nil {
		return err
	}
	return serve(l, quitEvent, background)
}

func namedEvent(name string) (windows.Handle, error) {
	text, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return 0, err
	}
	event, err := windows.CreateEvent(nil, 1, 0, text) // stays set until reset
	if errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		err = nil
	}
	return event, err
}

// claim reports whether this is the only running copy, and holds that until
// release. A handle on the named mutex is enough: Windows drops it if we crash.
func claim() (first bool, release func(), err error) {
	name, err := windows.UTF16PtrFromString(runningName)
	if err != nil {
		return false, nil, err
	}
	mutex, err := windows.CreateMutex(nil, false, name)
	release = func() { _ = windows.CloseHandle(mutex) }
	if errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		release()
		return false, func() {}, nil
	}
	return err == nil, release, err
}

func stopOther(quitEvent windows.Handle) error {
	if err := windows.SetEvent(quitEvent); err != nil {
		return err
	}
	for deadline := time.Now().Add(quitTimeout); time.Now().Before(deadline); time.Sleep(200 * time.Millisecond) {
		first, release, err := claim()
		release()
		if err != nil || first {
			return err
		}
	}
	return errors.New("the running server did not stop")
}

func serve(l layout, quitEvent windows.Handle, background bool) error {
	output, err := l.openLog()
	if err != nil {
		return fmt.Errorf("open the log: %w", err)
	}
	defer func() { _ = output.Close() }()
	log := slog.New(slog.NewTextHandler(output, nil))
	job, err := endWithUs()
	if err != nil {
		return fmt.Errorf("tie the server to this program: %w", err)
	}
	defer func() { _ = windows.CloseHandle(job) }()

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() {
		_, _ = windows.WaitForSingleObject(quitEvent, windows.INFINITE)
		cancel()
	}()
	s := supervisor{
		command: func() *exec.Cmd {
			cmd := hidden(l.server, l.serverArgs()...)
			cmd.Stdout, cmd.Stderr = output, output
			return cmd
		},
		started: func(cmd *exec.Cmd) {
			if err := assign(job, cmd); err != nil {
				log.Warn("the server would outlive this program", "error", err)
			}
			systray.SetTooltip(title)
		},
		stopped: func(err error) {
			log.Warn("the server ended and starts again", "error", err)
			systray.SetTooltip(title + ": not running")
		},
		stopTimeout: 20 * time.Second, minDelay: time.Second, maxDelay: time.Minute,
	}
	ended := make(chan struct{})
	open := func() {
		if err := openPage(ctx, l); err != nil && ctx.Err() == nil {
			log.Warn("the setup page did not open", "error", err)
		}
	}
	systray.Run(func() {
		systray.SetIcon(icon)
		systray.SetTooltip(title)
		systray.SetOnTapped(func() { go open() })
		page := systray.AddMenuItem("Open", "")
		logs := systray.AddMenuItem("Show log", "")
		systray.AddSeparator()
		leave := systray.AddMenuItem("Quit", "")
		go func() {
			for {
				select {
				case <-page.ClickedCh:
					go open()
				case <-logs.ClickedCh:
					_ = hidden("notepad.exe", l.logFile()).Start()
				case <-leave.ClickedCh:
					cancel()
				case <-ctx.Done():
					return
				}
			}
		}()
		go func() {
			defer systray.Quit()
			defer close(ended)
			s.run(ctx)
		}()
		if !background {
			go open()
		}
	}, cancel)
	<-ended
	return nil
}

// openPage asks the server to open its setup page. A server that is still
// starting gets some time.
func openPage(ctx context.Context, l layout) error {
	for deadline := time.Now().Add(openTimeout); ; {
		err := hidden(l.server, "setup", "-open", "-data-dir", l.data).Run()
		if err == nil || time.Now().After(deadline) {
			return err
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(time.Second):
		}
	}
}

// openLog starts a new log and keeps the one from the last start.
func (l layout) openLog() (*os.File, error) {
	if err := os.MkdirAll(l.logs, 0o700); err != nil {
		return nil, err
	}
	path := l.logFile()
	if err := os.Rename(path, filepath.Join(l.logs, "server.previous.log")); err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, err
	}
	return os.OpenFile(path, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600) //nolint:gosec // our own folder
}

func (l layout) logFile() string { return filepath.Join(l.logs, "server.log") }

// hidden runs a console program without its window.
func hidden(program string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(context.Background(), program, args...) //nolint:gosec // a program we installed, or Notepad
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NO_WINDOW}
	return cmd
}

// endWithUs makes a job whose processes Windows ends when this program does,
// however that happens. FFmpeg processes that the server starts join it too.
func endWithUs() (windows.Handle, error) {
	job, err := windows.CreateJobObject(nil, nil)
	if err != nil {
		return 0, err
	}
	limits := windows.JOBOBJECT_EXTENDED_LIMIT_INFORMATION{
		BasicLimitInformation: windows.JOBOBJECT_BASIC_LIMIT_INFORMATION{LimitFlags: windows.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE},
	}
	_, err = windows.SetInformationJobObject(job, windows.JobObjectExtendedLimitInformation,
		uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits))) // #nosec G103 -- the struct Windows asks for.
	return job, err
}

func assign(job windows.Handle, cmd *exec.Cmd) error {
	process, err := windows.OpenProcess(windows.PROCESS_SET_QUOTA|windows.PROCESS_TERMINATE, false, uint32(cmd.Process.Pid)) //nolint:gosec // a Windows process ID
	if err != nil {
		return err
	}
	defer func() { _ = windows.CloseHandle(process) }()
	return windows.AssignProcessToJobObject(job, process)
}
