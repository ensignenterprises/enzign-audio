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
	"slices"
	"sync"
	"sync/atomic"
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
	// runningName exists while a copy runs the server, and anyName while any
	// copy is open, also one that only opens the page.
	runningName = `Local\EnzignArchiveServerRunning`
	anyName     = `Local\EnzignArchiveServerOpen`
	quitName    = `Local\EnzignArchiveServerQuit`
	quitTimeout = 40 * time.Second
	openTimeout = time.Minute
	// signOutWait is less than Windows gives a program that is signing out.
	signOutWait  = 4 * time.Second
	signOutGrace = 20 * time.Second
)

func main() {
	err := start(os.Args[1:])
	if err != nil && slices.Contains(os.Args[1:], "-quit") {
		os.Exit(1) // the installer is waiting and shows its own message
	}
	if err != nil {
		showError(err)
		os.Exit(1)
	}
}

// showError returns once the person closed the message, or when this copy is
// asked to stop, so that an installer doesn't wait for someone to click.
func showError(problem error) {
	closed := make(chan struct{})
	go func() {
		defer close(closed)
		text, _ := windows.UTF16PtrFromString(problem.Error())
		caption, _ := windows.UTF16PtrFromString(title)
		_, _ = windows.MessageBox(0, text, caption, windows.MB_OK|windows.MB_ICONERROR)
	}()
	quitEvent, err := namedEvent(quitName)
	if err != nil {
		<-closed
		return
	}
	select {
	case <-closed:
	case <-untilSet(quitEvent).Done():
	}
}

func start(args []string) error {
	var background, quit, takeover bool
	for _, arg := range args {
		switch arg {
		case "-background":
			background = true
		case "-quit":
			quit = true
		case "-takeover": // from the copy that started this one; see handOver
			background, takeover = true, true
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
	if quit {
		return stopOthers(quitEvent)
	}
	// Held until this program ends, however it does.
	open, _, err := mark(anyName)
	if err != nil {
		return err
	}
	if takeover {
		running, _, err := mark(runningName) // came with this copy, so nobody else has it
		if err != nil {
			return err
		}
		waitForParent()
		return serve(l, quitEvent, []windows.Handle{running, open}, background)
	}
	// Someone who starts a second copy wants the page. If the first copy ends
	// before its server answers, this one runs the server instead.
	ctx := untilSet(quitEvent)
	for deadline := time.Now().Add(openTimeout); ; {
		running, first, err := mark(runningName)
		if err != nil {
			return err
		}
		if first {
			return serve(l, quitEvent, []windows.Handle{running, open}, background)
		}
		_ = windows.CloseHandle(running)
		if background {
			return nil
		}
		if done, err := openPage(ctx, l, deadline); done {
			return err
		}
	}
}

// untilSet returns a context that ends when the event is set.
func untilSet(event windows.Handle) context.Context {
	ctx, cancel := context.WithCancel(context.Background())
	go func() {
		_, _ = windows.WaitForSingleObject(event, windows.INFINITE)
		cancel()
	}()
	return ctx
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

// mark makes a name exist until every handle on it is closed, and reports
// whether it is new. Windows closes a program's handles when it ends.
func mark(name string) (handle windows.Handle, isNew bool, err error) {
	text, err := windows.UTF16PtrFromString(name)
	if err != nil {
		return 0, false, err
	}
	attributes := &windows.SecurityAttributes{InheritHandle: 1} // for handOver
	attributes.Length = uint32(unsafe.Sizeof(*attributes))
	handle, err = windows.CreateMutex(attributes, false, text)
	if errors.Is(err, windows.ERROR_ALREADY_EXISTS) {
		return handle, false, nil
	}
	return handle, err == nil, err
}

// stopOthers asks every other copy to end and waits until they have.
func stopOthers(quitEvent windows.Handle) error {
	for deadline := time.Now().Add(quitTimeout); time.Now().Before(deadline); time.Sleep(200 * time.Millisecond) {
		if err := windows.SetEvent(quitEvent); err != nil {
			return err
		}
		handle, alone, err := mark(anyName)
		if err != nil {
			return err
		}
		_ = windows.CloseHandle(handle)
		if alone {
			return windows.ResetEvent(quitEvent) // so that the next start isn't stopped too
		}
	}
	return errors.New("the running server did not stop")
}

// handOver starts a new copy that already holds this one's marks, so that at no
// moment does it look as if none is running.
func handOver(ctx context.Context, marks []windows.Handle) error {
	self, err := os.Executable()
	if err != nil {
		return err
	}
	cmd := exec.CommandContext(ctx, self, "-takeover") //nolint:gosec // this program
	cmd.SysProcAttr = &syscall.SysProcAttr{}
	for _, handle := range marks {
		cmd.SysProcAttr.AdditionalInheritedHandles = append(cmd.SysProcAttr.AdditionalInheritedHandles, syscall.Handle(handle))
	}
	return cmd.Start()
}

// waitForParent returns once the copy that handed over has ended.
func waitForParent() {
	parent, err := windows.OpenProcess(windows.SYNCHRONIZE, false, uint32(os.Getppid())) //nolint:gosec // a Windows process ID
	if err != nil {
		return // it has ended already
	}
	defer func() { _ = windows.CloseHandle(parent) }()
	_, _ = windows.WaitForSingleObject(parent, uint32(quitTimeout.Milliseconds())) //nolint:gosec // a short wait
}

// serve runs the server until someone quits or signs out. The server doesn't
// depend on the icon, which Windows can refuse while it is busy at sign-in.
func serve(l layout, quitEvent windows.Handle, marks []windows.Handle, background bool) error {
	output, err := l.openLog()
	if err != nil {
		return fmt.Errorf("open the log: %w", err)
	}
	log := slog.New(slog.NewTextHandler(output, nil))
	job, err := endWithUs()
	if err != nil {
		return fmt.Errorf("tie the server to this program: %w", err)
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	defer context.AfterFunc(untilSet(quitEvent), cancel)()
	var tip tooltip
	s := supervisor{
		command: func() *exec.Cmd {
			cmd := hidden(context.Background(), l.server, l.serverArgs()...)
			cmd.Stdout, cmd.Stderr = output, output
			return cmd
		},
		started: func(cmd *exec.Cmd) {
			if err := assign(job, cmd); err != nil {
				log.Warn("the server would outlive this program", "error", err)
			}
			tip.set(title)
		},
		stopped: func(err error) {
			log.Warn("the server ended and starts again", "error", err)
			tip.set(title + ": not running")
		},
		stopTimeout: 20 * time.Second, minDelay: time.Second, maxDelay: time.Minute,
	}
	ended := make(chan struct{})
	go func() {
		defer close(ended)
		s.run(ctx)
	}()
	var pages openings
	open := func() {
		if !pages.begin() {
			return
		}
		defer pages.end()
		for deadline := time.Now().Add(openTimeout); ; {
			done, err := openPage(ctx, l, deadline)
			if err != nil {
				log.Warn("the setup page did not open", "error", err)
			}
			if done {
				return
			}
		}
	}
	if !background {
		go open()
	}

	var signingOut, iconShown atomic.Bool
	go func() {
		<-ended
		pages.finish()
		// After a sign-out, Windows ends this program now, unless the sign-out
		// was called off. The icon is gone by then, so a new copy takes over,
		// unless someone asked for the end meanwhile.
		if signingOut.Load() && !setWithin(quitEvent, signOutGrace) {
			log.Info("the sign-out was called off; starting again")
			if err := handOver(context.WithoutCancel(ctx), marks); err != nil {
				log.Error("could not start again", "error", err)
			}
		} else if iconShown.Load() {
			systray.Quit() // takes the icon away
		}
		_ = output.Close()
		os.Exit(0) // the icon's own loop may never have started
	}()
	systray.Run(func() {
		iconShown.Store(true)
		showIcon(ctx, cancel, l, &tip, open)
	}, func() {
		if ctx.Err() != nil {
			return // we are quitting
		}
		signingOut.Store(true)
		cancel()
		// Windows waits about five seconds for this to return.
		select {
		case <-ended:
		case <-time.After(signOutWait):
		}
	})
	select {} // the goroutine above ends the program
}

func setWithin(event windows.Handle, wait time.Duration) bool {
	result, err := windows.WaitForSingleObject(event, uint32(wait.Milliseconds())) //nolint:gosec // a short wait
	return err == nil && result == windows.WAIT_OBJECT_0
}

// tooltip remembers the text from before the icon exists.
type tooltip struct {
	mu    sync.Mutex
	text  string
	shown bool
}

func (t *tooltip) set(text string) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.text = text
	if t.shown {
		systray.SetTooltip(text)
	}
}

func (t *tooltip) show() {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.shown = true
	systray.SetTooltip(t.text)
}

func showIcon(ctx context.Context, quit func(), l layout, tip *tooltip, open func()) {
	systray.SetIcon(icon)
	tip.show()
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
				_ = hidden(context.WithoutCancel(ctx), "notepad.exe", l.logFile()).Start()
			case <-leave.ClickedCh:
				quit()
			case <-ctx.Done():
				return
			}
		}
	}()
}

// openings counts the pages being opened, until the program ends.
type openings struct {
	mu     sync.Mutex
	active sync.WaitGroup
	closed bool
}

func (o *openings) begin() bool {
	o.mu.Lock()
	defer o.mu.Unlock()
	if o.closed {
		return false
	}
	o.active.Add(1)
	return true
}

func (o *openings) end() { o.active.Done() }

// finish lets no more begin and waits for the rest.
func (o *openings) finish() {
	o.mu.Lock()
	o.closed = true
	o.mu.Unlock()
	o.active.Wait()
}

// openPage asks the server once to open its setup page. A server that is still
// starting doesn't answer, so done is false and it waits a moment, until the
// deadline. Being asked to stop is no failure.
func openPage(ctx context.Context, l layout, deadline time.Time) (done bool, err error) {
	err = hidden(ctx, l.server, "setup", "-open", "-data-dir", l.data).Run()
	switch {
	case err == nil:
		return true, nil
	case ctx.Err() != nil:
		return true, nil //nolint:nilerr // see above
	case time.Now().After(deadline):
		return true, err
	}
	select {
	case <-ctx.Done():
		return true, nil
	case <-time.After(time.Second):
		return false, nil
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
func hidden(ctx context.Context, program string, args ...string) *exec.Cmd {
	cmd := exec.CommandContext(ctx, program, args...) //nolint:gosec // a program we installed, or Notepad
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
