#include "Flying.h"

#include "Companion.h"
#include "Dom/JsonObject.h"
#include "GameFramework/PlayerController.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Vehicle.h"

DEFINE_LOG_CATEGORY_STATIC(LogHarisFlying, Log, All);

namespace
{
	const TCHAR* const Views[] = { TEXT("nose"), TEXT("chase"), TEXT("cockpit"), TEXT("down") };
	const TCHAR* const Modes[] = { TEXT("ordinary"), TEXT("thermal"), TEXT("thermal-black"), TEXT("night") };
	const TCHAR* const Shapes[] = { TEXT("v"), TEXT("line"), TEXT("ahead") };
	const TCHAR* const ShapeNames[] = { TEXT("behind"), TEXT("beside"), TEXT("ahead") };
	// How far each view can be turned, as on the page
	constexpr double Least[] = { 0, 13, 0, 0 }, Most[] = { 89, 86, 89, 25 }, Side[] = { 180, 180, 120, 180 };
	constexpr double Every = 0.14, Soonest = 0.04; // seconds between two messages: usually, and when something has changed

	struct FHold { FKey Key; int32 Stick; double Way; };
	const TArray<FHold>& Holds()
	{
		static const TArray<FHold> All = { { EKeys::W, 0, 1 }, { EKeys::Up, 0, 1 }, { EKeys::S, 0, -1 }, { EKeys::Down, 0, -1 }, { EKeys::D, 1, 1 }, { EKeys::Right, 1, 1 }, { EKeys::A, 1, -1 }, { EKeys::Left, 1, -1 },
			{ EKeys::R, 2, 1 }, { EKeys::PageUp, 2, 1 }, { EKeys::F, 2, -1 }, { EKeys::PageDown, 2, -1 }, { EKeys::E, 3, 1 }, { EKeys::Q, 3, -1 } };
		return All;
	}

	FString Why(const TSharedPtr<FJsonObject>& Body)
	{
		FString Text;
		return Body.IsValid() && Body->TryGetStringField(TEXT("error"), Text) ? Text : FString(TEXT("No answer from HARIS"));
	}

	FString Quoted(const FString& Text)
	{
		return TEXT("\"") + Text.ReplaceCharWithEscapedChar() + TEXT("\"");
	}
}

FFlying::FFlying(ACompanion* InCompanion) : Companion(InCompanion), bAhead(!FParse::Param(FCommandLine::Get(), TEXT("NoPrediction")))
{
}

void FFlying::Tell(const FString& Text)
{
	Said = Text;
	SaidAt = FPlatformTime::Seconds();
	UE_LOG(LogHarisFlying, Display, TEXT("%s"), *Text);
}

FString FFlying::Note() const
{
	return !Said.IsEmpty() && FPlatformTime::Seconds() - SaidAt < 6 ? Said : FString();
}

FString FFlying::Banner() const
{
	return (IsDriven() ? TEXT("You are driving ") : TEXT("You are flying ")) + Vehicle + (bLost ? TEXT("  -  no answer from HARIS") : TEXT(""));
}

TArray<FString> FFlying::Help() const
{
	const TCHAR* const Moves = Last.Aircraft == TEXT("jet") ? TEXT("W S throttle   |   A D or Q E bank   |   R F climb") : IsDriven() ? TEXT("W S drive   |   Q E steer") : TEXT("W A S D move   |   Q E turn   |   R F climb");
	return { FString(Moves) + TEXT("   |   T G tilt   |   drag to look, wheel to zoom, double click to look ahead   |   P camera   |   I picture   |   M second picture"),
		TEXT("L light   |   0 to 3 wingmen   |   B their places   |   C their cameras   |   Enter take the one chosen on the map   |   V free view   |   Esc hand back   |   H hide this") };
}

void FFlying::Take(const FString& Which)
{
	ACompanion* Haris = Companion.Get();
	if (!Haris || bTaking || (Which == Vehicle && IsFlying()))
	{
		return;
	}
	if (Which.IsEmpty())
	{
		Tell(TEXT("Click on a vehicle first, then Enter to fly it"));
		return;
	}
	if (IsFlying())
	{
		Next = Which;
		HandBack();
		return;
	}
	bTaking = true;
	const TWeakPtr<FFlying> Me = AsShared();
	Haris->Ask(TEXT("POST"), TEXT("/flight/take"), TEXT("{\"id\": ") + Quoted(Which) + TEXT("}"), [Me, Which](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		const TSharedPtr<FFlying> This = Me.Pin();
		if (!This)
		{
			return;
		}
		This->bTaking = false;
		if (Status != 200 || !Body.IsValid() || !Body->TryGetStringField(TEXT("token"), This->Token))
		{
			This->Token.Empty();
			This->Tell(Why(Body));
			return;
		}
		++This->Flight;
		This->Limits = Handling::FLimits();
		const TSharedPtr<FJsonObject>* Said = nullptr; // an older HARIS doesn't say
		if (Body->TryGetObjectField(TEXT("limits"), Said))
		{
			(*Said)->TryGetNumberField(TEXT("maxSpeed"), This->Limits.Speed);
			(*Said)->TryGetNumberField(TEXT("minHeight"), This->Limits.Lowest);
			(*Said)->TryGetNumberField(TEXT("maxHeight"), This->Limits.Highest);
		}
		This->Vehicle = Which;
		This->View = This->Mode = This->Second = This->Wingmen = This->Places = 0;
		This->bLight = This->bWingViews = This->bLost = false;
		This->Last = FReply();
		This->Waiting = This->SentAt = 0;
		for (FLook& One : This->Looks)
		{
			One = FLook();
		}
		This->Tell(TEXT("You have ") + Which);
	});
}

void FFlying::Show(const FSticks* Sticks)
{
	const ACompanion* Haris = Companion.Get();
	const TObjectPtr<AVehicle>* Mine = Haris ? Haris->Everybody().Find(Vehicle) : nullptr;
	if (!Mine || !bAhead)
	{
		return;
	}
	if (Sticks)
	{
		(*Mine)->Steer(*Sticks, Limits);
	}
	else
	{
		(*Mine)->LetGo();
	}
}

void FFlying::Over()
{
	Show(nullptr);
	Token.Empty();
	Vehicle.Empty();
	bLost = false;
	const FString Other = Next;
	Next.Empty();
	if (!Other.IsEmpty())
	{
		Take(Other);
	}
}

void FFlying::HandBack()
{
	ACompanion* Haris = Companion.Get();
	if (!Haris || !IsFlying())
	{
		return;
	}
	const TWeakPtr<FFlying> Me = AsShared();
	Haris->Ask(TEXT("POST"), TEXT("/flight/give-back"), TEXT("{\"token\": ") + Quoted(Token) + TEXT("}"), [Me, Now = Flight](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		const TSharedPtr<FFlying> This = Me.Pin();
		if (!This || This->Flight != Now || !This->IsFlying())
		{
			return;
		}
		if (Status == 200 || Status == 410)
		{
			FString Task;
			const bool bTask = Status == 200 && Body.IsValid() && Body->TryGetStringField(TEXT("task"), Task) && Task != TEXT("null");
			This->Tell(Status == 410 ? Why(Body) : This->Vehicle + (bTask ? TEXT(" is back with the swarm and carries on with its task") : TEXT(" is back with the swarm")));
			This->Over();
			return;
		}
		This->Next.Empty();
		This->Tell(Why(Body));
	});
}

void FFlying::SetWing(int32 Many, int32 Where)
{
	ACompanion* Haris = Companion.Get();
	if (!Haris)
	{
		return;
	}
	Wingmen = Many;
	Places = Where;
	Tell(FString::Printf(TEXT("Wingmen: %d, %s"), Many, ShapeNames[Where]));
	const TWeakPtr<FFlying> Me = AsShared();
	Haris->Ask(TEXT("POST"), TEXT("/flight/wingmen"), FString::Printf(TEXT("{\"token\": %s, \"count\": %d, \"shape\": \"%s\"}"), *Quoted(Token), Many, Shapes[Where]), [Me, Many, Now = Flight](int32 Status, const TSharedPtr<FJsonObject>& Body)
	{
		const TSharedPtr<FFlying> This = Me.Pin();
		if (!This || This->Flight != Now || !This->IsFlying())
		{
			return;
		}
		int32 Came = 0;
		if (Status != 200 || !Body.IsValid())
		{
			This->Tell(Why(Body));
		}
		else if (Body->TryGetNumberField(TEXT("wingmen"), Came) && Came < Many)
		{
			This->Tell(Came > 0 ? FString::Printf(TEXT("Only %d can join now"), Came) : FString(TEXT("No drone can join now")));
		}
	});
}

void FFlying::Turn(double Right, double Down)
{
	FLook& Look = Looks[View];
	Look.Pan = Side[View] < 180 ? FMath::Clamp(Look.Pan + Right, -Side[View], Side[View]) : FRotator::NormalizeAxis(Look.Pan + Right);
	// The drones beside a boat or a truck are high above it: its driver can look up to them
	const double Up = IsDriven() && (View == 1 || View == 2) ? -50 : Least[View];
	Look.Tilt = FMath::Clamp(Look.Tilt + Down, Up, Most[View]);
}

void FFlying::Tick(APlayerController& Player, bool bHands, bool bOver)
{
	if (!IsFlying())
	{
		return;
	}
	const double Now = FPlatformTime::Seconds(), Seconds = FMath::Min(0.1, FApp::GetDeltaTime());
	FSticks Sticks;
	if (bHands)
	{
		const auto Pressed = [&](const FKey& One, const FKey& Other = EKeys::Invalid) { return Player.WasInputKeyJustPressed(One) || (Other.IsValid() && Player.WasInputKeyJustPressed(Other)); };
		if (Pressed(EKeys::Escape, EKeys::Gamepad_Special_Left))
		{
			HandBack();
		}
		double* const Each[] = { &Sticks.Forward, &Sticks.Right, &Sticks.Climb, &Sticks.Turn };
		for (const FHold& Hold : Holds())
		{
			*Each[Hold.Stick] += Player.IsInputKeyDown(Hold.Key) ? Hold.Way : 0;
		}
		// As on a drone's remote: climb and turn on the left, move on the right
		const auto Axis = [&](const FKey& Key) { const double V = Player.GetInputAnalogKeyState(Key); return FMath::Abs(V) < 0.12 ? 0 : V; };
		Sticks.Turn += Axis(EKeys::Gamepad_LeftX);
		Sticks.Climb += Axis(EKeys::Gamepad_LeftY);
		Sticks.Right += Axis(EKeys::Gamepad_RightX);
		Sticks.Forward += Axis(EKeys::Gamepad_RightY);
		for (double* One : Each)
		{
			*One = FMath::Clamp(*One, -1.0, 1.0);
		}

		bool bChanged = true;
		if (Pressed(EKeys::P, EKeys::Gamepad_FaceButton_Bottom))
		{
			View = (View + 1) % UE_ARRAY_COUNT(Views);
		}
		else if (Pressed(EKeys::I, EKeys::Gamepad_FaceButton_Right))
		{
			Mode = (Mode + 1) % UE_ARRAY_COUNT(Modes);
			Second = Second > 0 && Second - 1 == Mode ? 0 : Second;
		}
		else if (Pressed(EKeys::M, EKeys::Gamepad_FaceButton_Left))
		{
			// None, then each style but the main one's
			do
			{
				Second = (Second + 1) % (UE_ARRAY_COUNT(Modes) + 1);
			}
			while (Second > 0 && Second - 1 == Mode);
		}
		else if (Pressed(EKeys::L, EKeys::Gamepad_FaceButton_Top))
		{
			bLight = !bLight;
		}
		else if (Pressed(EKeys::C))
		{
			bWingViews = !bWingViews;
		}
		else
		{
			bChanged = false;
		}
		const FKey Numbers[] = { EKeys::Zero, EKeys::One, EKeys::Two, EKeys::Three }, Pad[] = { EKeys::NumPadZero, EKeys::NumPadOne, EKeys::NumPadTwo, EKeys::NumPadThree };
		for (int32 I = 0; I < 4; ++I)
		{
			if (Pressed(Numbers[I], Pad[I]))
			{
				SetWing(I, Places);
			}
		}
		const int32 More = Pressed(EKeys::Gamepad_DPad_Up) - Pressed(EKeys::Gamepad_DPad_Down);
		if (More != 0 && Wingmen + More >= 0 && Wingmen + More <= 3)
		{
			SetWing(Wingmen + More, Places);
		}
		if (Pressed(EKeys::B, EKeys::Gamepad_DPad_Right))
		{
			SetWing(Wingmen, (Places + 1) % UE_ARRAY_COUNT(Shapes));
		}

		const double Tilting = (Player.IsInputKeyDown(EKeys::G) || Player.IsInputKeyDown(EKeys::Gamepad_LeftShoulder) ? 1.0 : 0.0) - (Player.IsInputKeyDown(EKeys::T) || Player.IsInputKeyDown(EKeys::Gamepad_RightShoulder) ? 1.0 : 0.0);
		if (Tilting != 0)
		{
			Turn(0, Tilting * 40 * Seconds);
			bChanged = true;
		}
		// The mouse, on the large picture
		FLook& Look = Looks[View];
		if (bOver && Pressed(EKeys::LeftMouseButton))
		{
			bDragging = true;
			if (Now - Clicked < 0.35)
			{
				Look = FLook();
				bChanged = true;
			}
			Clicked = Now;
		}
		bDragging &= Player.IsInputKeyDown(EKeys::LeftMouseButton);
		if (bDragging)
		{
			double Right = 0, Up = 0;
			Player.GetInputMouseDelta(Right, Up);
			if (Right != 0 || Up != 0)
			{
				// The engine gives 0.07 for each step of the mouse, about a pixel
				const double Per = 0.15 / 0.07 / Look.Zoom;
				Turn(Right * Per, -Up * Per);
				bChanged = true;
			}
		}
		const int32 Closer = Pressed(EKeys::MouseScrollUp) - Pressed(EKeys::MouseScrollDown);
		if (bOver && Closer != 0)
		{
			Look.Zoom = FMath::Clamp(Look.Zoom * FMath::Pow(1.15, Closer), 1.0, 8.0);
			bChanged = true;
		}
		bSoon |= bChanged;
	}
	else
	{
		bDragging = false;
	}
	Show(&Sticks);
	// Steadily, also when nothing is held, or HARIS would think that nobody is there; and at once when something changes. One
	// at a time, so that none arrives late
	const double Since = Now - SentAt;
	if ((Waiting > 0 && Now - Waiting < 1) || !IsFlying())
	{
		return;
	}
	if (Since >= Every || (Since >= Soonest && (bSoon || !Sticks.IsLike(Sent))))
	{
		Send(Sticks);
	}
}

void FFlying::Send(const FSticks& Sticks)
{
	ACompanion* Haris = Companion.Get();
	if (!Haris)
	{
		return;
	}
	const FLook& Look = Looks[View];
	SentAt = Waiting = FPlatformTime::Seconds();
	Sent = Sticks;
	bSoon = false;
	const FString Other = Second > 0 ? FString::Printf(TEXT(", \"second\": \"%s\""), Modes[Second - 1]) : FString();
	const FString Body = FString::Printf(TEXT("{\"token\": %s, \"forward\": %.3f, \"right\": %.3f, \"climb\": %.3f, \"turn\": %.3f, \"tilt\": %.2f, \"pan\": %.2f, \"zoom\": %.3f, \"mode\": \"%s\", \"view\": \"%s\", \"light\": %s, \"wingViews\": %s%s}"),
		*Quoted(Token), Sticks.Forward, Sticks.Right, Sticks.Climb, Sticks.Turn, Look.Tilt, Look.Pan, Look.Zoom, Modes[Mode], Views[View], bLight ? TEXT("true") : TEXT("false"), bWingViews ? TEXT("true") : TEXT("false"), *Other);
	const TWeakPtr<FFlying> Me = AsShared();
	Haris->Ask(TEXT("POST"), TEXT("/flight/stick"), Body, [Me, Now = Flight](int32 Status, const TSharedPtr<FJsonObject>& Answer)
	{
		const TSharedPtr<FFlying> This = Me.Pin();
		if (!This || This->Flight != Now || !This->IsFlying())
		{
			return;
		}
		This->Waiting = 0;
		if (Status == 410)
		{
			This->Tell(This->Vehicle + TEXT(": ") + Why(Answer));
			This->Over();
			return;
		}
		This->bLost = Status != 200 || !Answer.IsValid();
		if (This->bLost)
		{
			return;
		}
		FReply& To = This->Last;
		Answer->TryGetNumberField(TEXT("speed"), To.Speed);
		Answer->TryGetNumberField(TEXT("height"), To.Height);
		Answer->TryGetNumberField(TEXT("heading"), To.Heading);
		Answer->TryGetNumberField(TEXT("battery"), To.Battery);
		Answer->TryGetStringField(TEXT("aircraft"), To.Aircraft);
		const TArray<TSharedPtr<FJsonValue>>* Wing = nullptr;
		To.Wingmen = Answer->TryGetArrayField(TEXT("wingmen"), Wing) ? Wing->Num() : 0;
	});
}
